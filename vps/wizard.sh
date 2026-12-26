#!/usr/bin/env bash
# Встроенный мастер. Без параметров установки выполняется только проверка.
# Мастер передаёт только подтверждённый план. Перед каждым действием сверяем его ещё раз.
set -euo pipefail
export LC_ALL=C
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
umask 077
fail() { printf 'RYADOM_ERR %s\n' "$1" >&2; exit 3; }
step() { printf 'RYADOM_STEP %s\n' "$1" >&2; }
base=/opt/ryadom-link
unit=/etc/systemd/system/ryadom-link.service
service=ryadom-link.service
[ "$(id -u)" = 0 ] || fail notroot
[ -d /run/systemd/system ] || fail nosystemd
for util in systemctl base64 sha256sum awk; do
    command -v "$util" >/dev/null || fail "need-$util"
done
version=$(systemctl --version | awk 'NR==1{print $2}')
[[ $version =~ ^[0-9]+$ ]] && (( version >= 248 )) || fail nosystemd
[[ $owner =~ ^[0-9a-f]{32}$ ]] || fail owner
ports='7443 9443 10443 17443 27443'
present=no
if [ -e "$base" ] || [ -L "$base" ] || [ -e "$unit" ] || [ -L "$unit" ]; then
    # Не присваиваем чужую установку и не перезапускаем уже работающий сервер.
    [ -d "$base" ] && [ ! -L "$base" ] && [ -f "$unit" ] && [ ! -L "$unit" ] &&
        [ "$(stat -c %u:%a "$base")" = '0:700' ] && [ -f "$base/owner" ] &&
        [ "$(cat "$base/owner")" = "$owner" ] || fail occupied
    port=$(cat "$base/port")
    [[ $port =~ ^[0-9]+$ && " $ports " = *" $port "* ]] || fail occupied
    present=yes
    if ! systemctl is-active --quiet "$service"; then
        # Запускать можно только прежнюю службу этого ПК, без подмены файла и дополнений.
        cmp -s "$base/unit" "$unit" && [ "$(systemctl show -p FragmentPath --value "$service")" = "$unit" ] &&
            [ -z "$(systemctl show -p DropInPaths --value "$service")" ] || fail occupied
        present=stopped
    fi
    if ! grep -Fxq 'StateDirectory=ryadom-link' "$unit"; then
        cmp -s "$base/unit" "$unit" && [ "$(systemctl show -p FragmentPath --value "$service")" = "$unit" ] &&
            [ -z "$(systemctl show -p DropInPaths --value "$service")" ] || fail occupied
        present=upgrade
    fi
    fw=keep
else
    load=$(systemctl show -p LoadState --value "$service" || :)
    [ "$load" = not-found ] || fail occupied
fi

# Пакеты выбирает сам сервер из фиксированного списка. Не исполняем данные клиента.
manager=
netpkg=iproute2
if command -v apt-get >/dev/null; then manager=apt
elif command -v dnf >/dev/null; then manager=dnf; netpkg=iproute; fi
need=()
python=/usr/bin/python3
python_ok() {
    [ -x "$1" ] && "$1" -IB -c 'import sys,asyncio,ssl; sys.exit(sys.version_info < (3, 10))' </dev/null
}
if ! python_ok "$python"; then
    if [ "$manager" = dnf ]; then
        python=/usr/bin/python3.11
        python_ok "$python" || need+=(python3.11)
    elif [ ! -x "$python" ]; then need+=(python3)
    else fail python; fi
fi
command -v openssl >/dev/null || need+=(openssl)
command -v ss >/dev/null || need+=("$netpkg")
if (( ${#need[@]} )); then
    [ -n "$manager" ] || fail packages-unsupported
    list=$(IFS=,; printf '%s:%s' "$manager" "${need[*]}")
    if [ "$requested" = check ]; then printf 'RYADOM_PACKAGES=%s\n' "$list"; exit 0; fi
    [ "$requested" = packages ] && [ "${approved_packages:-}" = "$list" ] || fail changed
elif [ "$requested" = packages ]; then fail changed
elif [ "$present" = stopped ] || { [ "$present" = upgrade ] && ! systemctl is-active --quiet "$service"; }; then
    inuse=$(ss -H -ltn "sport = :$port") || fail check
    [ -z "$inuse" ] || fail port-taken
elif [ "$present" = no ]; then
    fw=manual
    if command -v ufw >/dev/null; then
        state=$(ufw status </dev/null) || fail firewall
        case "$state" in
            'Status: active'*) fw=ufw ;;
            'Status: inactive'*) ;;
            *) fail firewall ;;
        esac
    fi
    port=
    for p in $ports; do
        inuse=$(ss -H -ltn "sport = :$p") || fail check
        [ -z "$inuse" ] || continue
        port=$p
        break
    done
    [ -n "$port" ] || fail busy
    # Если правило на этот порт уже существует, не меняем его.
    if [ "$fw" = ufw ] && grep -Eq "(^|[^0-9])$port([^0-9]|$)" <<<"$state"; then fw=manual; fi
fi
if [ "$requested" = check ]; then
    printf 'RYADOM_PORT=%s\nRYADOM_FIREWALL=%s\nRYADOM_PRESENT=%s\n' "$port" "$fw" "$present"
    exit 0
fi
# PACKAGES_ONLY
if [ "$requested" = packages ]; then
    if [ "$manager" = apt ]; then
        export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=l
        apt-get -q -o Acquire::Retries=1 -o APT::Update::Error-Mode=any update </dev/null >/dev/null 2>&1 || fail repository
        apt-get -q -y --no-remove --no-upgrade --no-install-recommends -o DPkg::Lock::Timeout=30 \
            install "${need[@]}" </dev/null >/dev/null 2>&1 || fail packages
    else
        dnf -q -y --setopt=install_weak_deps=False install "${need[@]}" </dev/null >/dev/null 2>&1 || fail packages
    fi
    printf 'RYADOM_INSTALLED=ok\n'
    exit 0
fi
# INSTALL_ONLY
[ "$requested" = "$port" ] && [ "$approved_fw" = "$fw" ] && [ "$approved_present" = "$present" ] || fail changed
pin() {
    openssl x509 -in "$base/relay.pem" -noout -pubkey | openssl pkey -pubin -outform DER |
        openssl dgst -sha256 -binary | openssl base64 -A | tr '+/' '-_' | tr -d '='
}
report() {
    fingerprint=$(pin)
    secret=$("$python" -IB -c 'import json,sys; print(json.load(open(sys.argv[1]))["secret"])' "$base/relay.json")
    printf 'RELAY_PIN=%s\nRELAY_SECRET=%s\n' "$fingerprint" "$secret"
}
if [ "$present" = yes ]; then report; exit 0; fi
wait_listener() {
    local pid
    for _ in {1..30}; do
        pid=$(systemctl show -p MainPID --value "$service")
        if [[ $pid =~ ^[1-9][0-9]*$ ]] && ss -H -ltnp "sport = :$port" | grep -F "pid=$pid," >/dev/null; then return 0; fi
        sleep 0.2
    done
    fail service
}
if [ "$present" = upgrade ]; then
    # Только установленный мастером экземпляр того же ПК, после отдельного подтверждения.
    declare -F ryadom_files >/dev/null || fail badcopy
    step files
    tmpdir=$(mktemp -d "$base/update.XXXXXXXX") || fail files
    cleanup_update() { rm -f -- "$tmpdir"/{relay.py,old,unit,oldunit}; rmdir -- "$tmpdir" || :; }
    trap cleanup_update EXIT
    (base="$tmpdir"; ryadom_files)
    "$python" -IB "$tmpdir/relay.py" --config "$base/relay.json" --check </dev/null || fail config
    [ -f "$base/relay.py" ] && [ ! -L "$base/relay.py" ] && [ ! -L "$base/unit" ] || fail occupied
    cp -p "$base/relay.py" "$tmpdir/old"
    cp -p "$unit" "$tmpdir/oldunit"
    cat "$unit" > "$tmpdir/unit"
    printf '\n[Service]\nStateDirectory=ryadom-link\nStateDirectoryMode=0700\n' >> "$tmpdir/unit"
    running=0
    if systemctl is-active --quiet "$service"; then running=1; fi
    restore_update() {
        cp -p "$tmpdir/old" "$base/relay.py"
        cp "$tmpdir/oldunit" "$base/unit"
        cp -p "$tmpdir/oldunit" "$unit"
        systemctl daemon-reload || :
        if [ "$running" = 1 ]; then systemctl restart "$service" || :; else systemctl stop "$service" || :; fi
        cleanup_update
    }
    trap restore_update EXIT
    trap 'exit 1' HUP INT TERM
    mv "$tmpdir/relay.py" "$base/relay.py"
    cp "$tmpdir/unit" "$base/unit"
    cp "$tmpdir/unit" "$unit"
    step service
    systemctl daemon-reload && systemctl restart "$service" </dev/null || fail service
    wait_listener
    report
    trap - EXIT HUP INT TERM
    cleanup_update
    exit 0
fi
if [ "$present" = stopped ]; then
    step service
    systemctl start "$service" </dev/null || fail service
    wait_listener
    report
    exit 0
fi
declare -F ryadom_files >/dev/null || fail badcopy
[ -d /opt ] || mkdir -m 755 /opt || fail files
mkdir -m 700 "$base" || fail occupied
created_unit=0
created_rule=0
rollback() {
    if [ "$created_rule" = 1 ]; then ufw --force delete allow proto tcp from 0.0.0.0/0 to any port "$port" >/dev/null 2>&1 || :; fi
    if [ "$created_unit" = 1 ]; then
        systemctl disable --now "$service" >/dev/null 2>&1 || :
        rm -f -- "$unit"
        systemctl daemon-reload || :
    fi
    rm -f -- "$base"/{owner,port,relay.py,relay.pem,relay.key,relay.json,unit}
    rmdir -- "$base" || :
}
trap rollback EXIT
trap 'exit 1' HUP INT TERM
step files
printf '%s\n' "$owner" >"$base/owner"
printf '%s\n' "$port" >"$base/port"
ryadom_files
openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -sha256 -subj /CN=ryadom-link \
    -keyout "$base/relay.key" -out "$base/relay.pem" </dev/null >/dev/null 2>&1 || fail cert
"$python" -IB -c 'import json,secrets,sys
p=int(sys.argv[1])
print(json.dumps(dict(pc_port=p,client_port=p,browser=False,listen=["0.0.0.0"],secret=secrets.token_hex(32))))' "$port" >"$base/relay.json"
"$python" -IB "$base/relay.py" --config "$base/relay.json" --check </dev/null || fail config
step service
# Путь подставляет сам systemd при запуске. В версии 249 ещё нет сокращения %d.
cat >"$base/unit" <<UNIT
[Unit]
Description=Ryadom single port relay
After=network.target
[Service]
DynamicUser=yes
LoadCredential=relay.py:/opt/ryadom-link/relay.py
LoadCredential=relay.key:/opt/ryadom-link/relay.key
LoadCredential=relay.pem:/opt/ryadom-link/relay.pem
LoadCredential=relay.json:/opt/ryadom-link/relay.json
ExecStart=$python -IB \${CREDENTIALS_DIRECTORY}/relay.py --config \${CREDENTIALS_DIRECTORY}/relay.json
Restart=on-failure
RestartSec=3
NoNewPrivileges=yes
CapabilityBoundingSet=
ProtectSystem=strict
ProtectHome=yes
PrivateTmp=yes
PrivateDevices=yes
ProtectKernelTunables=yes
ProtectControlGroups=yes
RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX
RestrictSUIDSGID=yes
UMask=0077
StateDirectory=ryadom-link
StateDirectoryMode=0700
MemoryMax=256M
TasksMax=64
LimitNOFILE=4096
[Install]
WantedBy=multi-user.target
UNIT
(set -C; cat "$base/unit" > "$unit") || fail occupied
created_unit=1
chmod 644 "$unit"
systemctl daemon-reload && systemctl enable --now "$service" </dev/null || fail service
wait_listener
step network
if [ "$fw" = ufw ]; then
    result=$(ufw allow proto tcp from 0.0.0.0/0 to any port "$port" comment 'Ryadom link' </dev/null) || fail firewall
    case "$result" in *'Rule added'*) created_rule=1 ;; *) fail firewall ;; esac
fi
report
trap - EXIT HUP INT TERM
