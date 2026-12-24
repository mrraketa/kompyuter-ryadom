"""Windows. Пустой Debian 12 nocloud, QEMU без сети, изменения только в снимке диска.

Не требует SSH. Для проверки APT укажи пакет iproute2 от той же версии Debian.
В госте создаётся одноразовый файловый репозиторий из проверенного deb.
"""
import argparse
import base64
import hashlib
import io
import os
from pathlib import Path
import re
import subprocess as sp
import tarfile
import tempfile
import threading
import time

root = Path(__file__).resolve().parents[3]
guest = r"""set -euo pipefail
[[ "$PWD" == /tmp/lab && -b /dev/vdb && "$(cat /sys/block/vdb/ro)" == 1 && "$(systemd-detect-virt)" == qemu ]] || exit 2
trap 'echo "LAB error at line $LINENO"' ERR
echo "LAB $(cat /etc/debian_version) $(systemctl --version | head -1)"
command -v python3 openssl ss || :
dpkg-query -W iproute2 openssl python3 || :
id=$(tr -d - </proc/sys/kernel/random/uuid)
run(){
    { printf 'owner=%s\nrequested=%s\napproved_fw=%s\napproved_present=%s\napproved_packages=%s\n' "$id" "$1" "${2:-}" "${3:-}" "${4:-}"
      if [ "${3:-}" = no ]; then cat files; fi
      case "$1" in
        check) sed '/^# PACKAGES_ONLY/,$d' wizard.sh ;;
        packages) sed '/^# INSTALL_ONLY/,$d' wizard.sh ;;
        *) cat wizard.sh ;;
      esac
    } | bash -s >result
}
if [[ -f iproute2.deb ]]; then
    # Одноразовый диск, пакеты только с диска стенда.
    mkdir /tmp/repo
    cp iproute2.deb /tmp/repo
    cd /tmp/repo
    { dpkg-deb -f iproute2.deb
      echo "Filename: ./iproute2.deb"
      echo "Size: $(stat -c %s iproute2.deb)"
      echo "SHA256: $(sha256sum iproute2.deb | cut -d' ' -f1)"
      echo
    } >Packages
    echo 'deb [trusted=yes] file:/tmp/repo ./' >lab.list
    printf '%s\n' 'Dir::Etc::sourcelist "/tmp/repo/lab.list";' 'Dir::Etc::sourceparts "-";' >lab.conf
    export APT_CONFIG=/tmp/repo/lab.conf
    cd /tmp/lab
    dpkg --remove netplan.io iproute2
    run check
    grep -Fx 'RYADOM_PACKAGES=apt:iproute2' result
    if command -v ss; then exit 4; fi
    run packages '' '' apt:iproute2
    grep -Fx 'RYADOM_INSTALLED=ok' result
    command -v ss
    echo 'LAB real APT OK'
fi
run check
grep '^RYADOM_' result
grep -q '^RYADOM_PORT=7443$' result
[ ! -e /opt/ryadom-link ] && [ ! -e /etc/systemd/system/ryadom-link.service ] || exit 5
echo 'LAB preflight OK'
start=$SECONDS
run 7443 manual no
echo "LAB install took $((SECONDS-start)) s"
grep -q '^RELAY_SECRET=.' result
cp result previous
systemctl is-enabled ryadom-link
systemctl is-active ryadom-link
python3 -IB - <<'PY'
import json, socket, ssl
ctx = ssl.create_default_context(cafile='/opt/ryadom-link/relay.pem')
with socket.create_connection(('127.0.0.1',7443), timeout=15) as conn:
    conn.sendall(b'RYADOM2\n')
    with ctx.wrap_socket(conn,server_hostname='ryadom-link') as ctrl:
        secret = json.load(open('/opt/ryadom-link/relay.json'))['secret']
        ctrl.sendall(b'RYADOM1 CTRL '+secret.encode()+b'\n')
        assert ctrl.makefile('rb').readline() == b'OK 1\n'
PY
echo 'LAB installed + TLS OK'
run check
grep -q RYADOM_PRESENT=yes result
run 7443 keep yes
cmp previous result
echo 'LAB idempotent OK'
systemctl stop ryadom-link
run check
grep -q RYADOM_PRESENT=stopped result
run 7443 keep stopped
cmp previous result
systemctl is-active ryadom-link
echo 'LAB restarted OK'
echo 'LAB all OK'
"""


def verify(path, algorithm, expected):
    with path.open("rb") as source:
        if hashlib.file_digest(source, algorithm).hexdigest() != expected.lower():
            raise ValueError("Контрольная сумма не совпала, запуск отменён")


def pack(folder, deb):
    relay = (root/"vps/relay.py").read_bytes()
    files = (b"ryadom_files() {\nbase64 -d > \"$base/relay.py\" <<'DATA'\n"
             + base64.encodebytes(relay)
             + b"DATA\n(cd \"$base\" && sha256sum -c --quiet) <<'HASH'\n"
             + hashlib.sha256(relay).hexdigest().encode() + b'  relay.py\nHASH\n}\n')
    body = (root/"vps/wizard.sh").read_text(encoding="utf-8-sig").encode()
    with tarfile.open(folder/"test.tar","w") as tar:
        if deb:
            tar.add(deb, arcname="iproute2.deb", recursive=False)
        for name, data in [("wizard.sh",body), ("files",files), ("test.sh",guest.encode())]:
            info = tarfile.TarInfo(name)
            info.size = len(data)
            tar.addfile(info,io.BytesIO(data))


def run(args, folder):
    cmd = [str(args.qemu), "-machine","pc,accel=tcg", "-cpu","max","-m","352","-smp","1",
           "-L",str(args.qemu.parent/"share"),"-display","none","-serial","stdio",
           "-monitor","none","-net","none","-no-reboot",
           "-drive","file="+str(args.image)+",format=qcow2,if=virtio,snapshot=on",
           "-drive","file=test.tar,format=raw,if=virtio,readonly=on"]
    buf = bytearray()
    vm = sp.Popen(cmd, stdin=sp.PIPE, stdout=sp.PIPE, stderr=sp.STDOUT, cwd=folder,
                  creationflags=sp.CREATE_NO_WINDOW | sp.IDLE_PRIORITY_CLASS)

    def pump():
        while data := os.read(vm.stdout.fileno(),4096):
            buf.extend(data)

    def wait(pattern, timeout):
        deadline = time.monotonic()+timeout
        while time.monotonic()<deadline:
            if re.search(pattern,buf):
                return
            if vm.poll() is not None:
                break
            time.sleep(.2)
        raise TimeoutError("Виртуальная машина не ответила")

    def send(line):
        # При эмуляции UART потери символов возможны уже после 16 байт.
        for c in line.encode()+b"\n":
            vm.stdin.write(bytes([c]))
            vm.stdin.flush()
            time.sleep(.075)

    thread=threading.Thread(target=pump,daemon=True)
    thread.start()
    try:
        wait(rb"Debian GNU/Linux 12 [^\r\n]+ ttyS0\s+[^ ]+ login: ",200)
        send("root")
        wait(rb"root@[^\r\n]+:~# ",40)
        send("mkdir /tmp/lab && cd /tmp/lab && tar xf /dev/vdb && bash test.sh ; echo END-$((33+1))")
        wait(b"END-34",420)
        if b"LAB all OK" not in buf or (args.iproute2 and b"LAB real APT OK" not in buf):
            raise RuntimeError("Ошибка проверки в Debian")
    finally:
        if vm.poll() is None:
            vm.kill()
        vm.wait(20)
        thread.join(5)
        for line in buf.decode(errors="replace").splitlines():
            if line.startswith(("LAB ", "RYADOM_STEP ", "RYADOM_ERR ", "RYADOM_PACKAGES=")):
                print(line)


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--image",type=Path,required=True)
    parser.add_argument("--sha512",required=True)
    parser.add_argument("--qemu",type=Path,required=True)
    parser.add_argument("--iproute2",type=Path)
    parser.add_argument("--deb-sha256",default="")
    args=parser.parse_args()
    args.image=args.image.resolve(strict=True)
    args.qemu=args.qemu.resolve(strict=True)
    if "," in str(args.image):
        parser.error("В пути образа не должно быть запятых")
    verify(args.image,"sha512",args.sha512)
    if args.iproute2:
        verify(args.iproute2,"sha256",args.deb_sha256)
    with tempfile.TemporaryDirectory(prefix="ryadom-debian-") as tmp:
        pack(Path(tmp),args.iproute2)
        run(args,Path(tmp))
