"""Windows. Изолированный Cloud Image Ubuntu или Debian, настоящий OpenSSH и клиент ПК.

Входные файлы задаются явно. Нужны QEMU с SLIRP, pycdlib, OpenSSH и JDK.
Только 127.0.0.1. Основная программа, её ключи и серверы не используются.
"""
import argparse
import base64
import hmac
import hashlib
import importlib.util
import io
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess as sp
import tempfile
import time
import urllib.parse

import pycdlib

here = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("guided", here/"proverka-wizard.py")
gui = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gui)
st = gui.st
need = gui.need


def setup_auth(directory):
    # Случайный ключ существует только в одноразовой копии ПК.
    key=secrets.token_bytes(20)
    with (directory/"txt"/"totp.txt").open("xb") as f:
        f.write(base64.b32encode(key))
    return key


def check_login(d, fingerprint, key, after=-1, endpoint=None):
    # Второй вход использует следующий 30-секундный код. Код и ключ не журналируем.
    while int(time.time()//30)<=after:
        time.sleep(.2)
    step=int(time.time()//30)
    digest=hmac.digest(key,step.to_bytes(8,"big"),"sha1")
    i=digest[-1]&15
    code=(int.from_bytes(digest[i:i+4],"big") & 0x7fffffff)%1000000
    auth=sp.run(["java"]+([] if endpoint else ["-Dryadom.test.ephemeral=true"])+["-cp",str(d/"classes"),"WizardLogin"]+([endpoint] if endpoint else []),
                cwd=d,input=(fingerprint+"\n%06d\n"%code).encode(),capture_output=True,timeout=40)
    if auth.returncode!=0:
        line=re.search(rb"WizardLogin\.java:(\d+)",auth.stderr)
        print("Этап проверки Android",int(line[1]) if line else "-",flush=True)
    need(auth.returncode==0 and auth.stdout.strip()==b"accepted","Android через VPS: аутентификатор, /stat 200, повтор кода отклонён")
    return step


def prepare(directory, ufw, account="ubuntu", local_hash=None):
    keys = directory/"txt"/"vps"
    keys.mkdir(parents=True)
    key = keys/"id_ed25519"
    sp.run([st.KEYGEN, "-q", "-t", "ed25519", "-N", "", "-f", str(key), "-C", "local-lab"], check=True)
    pub = key.with_suffix(".pub").read_text().strip()
    # Неподключённый к интернету гость. Вместо занятого сайтом порта ставим
    # обычный слушающий сокет без обработки запросов внутри виртуальной машины.
    config = """#cloud-config
ssh_pwauth: false
ssh_authorized_keys:
  - """ + pub + """
apt:
  preserve_sources_list: true
runcmd:
  - |
    set -e
    systemctl is-active --quiet ssh.socket || systemctl start ssh.service
    systemd-run --unit=lab-port /usr/bin/python3 -c 'import socket,time; s=socket.socket(); s.bind(("127.0.0.1",7443)); s.listen(); time.sleep(4200)'
    for key in /etc/ssh/ssh_host_*_key.pub; do
      echo LAB_PUBLIC $(cut -d' ' -f1,2 "$key") >/dev/ttyS0
    done
    echo LAB_UP >/dev/ttyS0
"""
    if local_hash:
        # Пароль выдаётся только для одноразовой учебной Ubuntu на петле.
        if account != "ubuntu" or not re.fullmatch(r"\$6\$[A-Za-z0-9./]+\$[A-Za-z0-9./]+", local_hash):
            raise ValueError("Неверный формат тестовой учётной записи")
        config=config.replace("ssh_pwauth: false", """ssh_pwauth: true
chpasswd:
  expire: false
  users:
    - name: ubuntu
      type: hash
      password: '""" + local_hash + """'""")
    if account == "root":
        # Эмулируем начальную выдачу ключа root в одноразовом госте без сети.
        config = config.replace("ssh_authorized_keys:", """disable_root: false
users:
  - default
  - name: root
    ssh_authorized_keys:
      - """ + pub + """
ssh_authorized_keys:""")
    if ufw:
        # Только внутри одноразовой ВМ. Доступа к брандмауэру хоста у неё нет.
        config = config.replace("    systemd-run", """    command -v ufw || { echo LAB_NO_UFW >/dev/ttyS0; exit 1; }
    ufw allow 22/tcp
    ufw --force enable
    ufw status | grep -q 'Status: active'
    echo LAB_UFW >/dev/ttyS0
    systemd-run""")
    iso = pycdlib.PyCdlib()
    iso.new(vol_ident='CIDATA', interchange_level=3, rock_ridge="1.09", joliet=3)
    for name, data in [("user-data",config), ("meta-data","instance-id: lab-" + secrets.token_hex(6) + "\nlocal-hostname: lab\n")]:
        raw = data.encode()
        iso.add_fp(io.BytesIO(raw), len(raw), iso_path="/"+name.upper().replace("-", "_")+";1",
                   rr_name=name, joliet_path="/"+name)
    iso.write(str(directory/"seed.iso"))
    iso.close()


def run_vm(args, d, virtual_clock=False):
    firmware = args.qemu.parent/"share"
    cmd = [str(args.qemu),"-machine","pc,accel=tcg","-cpu","max","-smp","1","-m","640",
           "-L",str(firmware),"-display","none","-monitor","none","-serial","file:console.txt",
           "-no-reboot","-drive","file="+str(args.image)+",format=qcow2,if=virtio,snapshot=on",
           "-cdrom","seed.iso","-netdev","user,id=lab,restrict=on,hostfwd=tcp:127.0.0.1:22-:22,hostfwd=tcp:127.0.0.1:9443-:9443",
           "-device","virtio-net-pci,netdev=lab"]
    if virtual_clock:
        cmd[2]+=",hpet=off"
        cmd.extend(["-rtc","clock=vm","-icount","shift=3,sleep=on"])
    return sp.Popen(cmd,cwd=d,creationflags=sp.CREATE_NO_WINDOW | sp.IDLE_PRIORITY_CLASS,stdin=sp.DEVNULL)


def setup_wizard(d, vm, expected, public_keys, account, password=None):
    data={"ip":account+"@127.0.0.1"}
    if password is not None:
        data["pass"]=password
    post = urllib.parse.urlencode(data)
    need(st.req("POST","/test-master?guided=1",post)[1].strip()=="ok", "вход в мастер")
    deadline = time.monotonic()+220
    answered = set()
    while time.monotonic()<deadline:
        if vm.poll() is not None:
            raise RuntimeError("Linux остановлен")
        state = gui.state()
        if state["result"] != "run":
            if state["result"] != "ok":
                print("Ошибка мастера", state.get("error","")[:155])
            need(not expected and state["result"]=="ok" and state["ready"]=="1", "мастер проверил маршрут /hello")
            return
        title = state.get("confirm")
        if title and title not in answered:
            need(expected and expected.pop(0) == title, "подтверждение «"+title+"»")
            if title == "Ключ совпадает":
                hosts = list((d/"txt"/"vps").glob("verify-*"))
                need(len(hosts)==1, "есть первый ключ")
                actual = " ".join(hosts[0].read_text().strip().split()[1:3])
                need(actual in public_keys, "ключ SSH совпал с консолью виртуальной машины")
            answered.add(title)
            need(st.req("POST","/test-master?answer=yes","")[0]==200, "ответ мастеру")
        time.sleep(.2)
    raise TimeoutError("Мастер не завершён")


def main(args):
    with args.image.open("rb") as image:
        need(hashlib.file_digest(image,"sha256").hexdigest() == args.sha256.lower(), "SHA256 образа")
    base = Path(tempfile.gettempdir())/"ryadom-stend"
    base.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base,prefix="wizard-") as tmp:
        d=Path(tmp)
        prepare(d,args.ufw,args.account)
        key=setup_auth(d)
        server=st.Srv(st.copy_server(str(args.exe),tmp), str(Path(st.KEYGEN).parent))
        vm=run_vm(args,d)
        try:
            print("Загрузка",args.image.name, "SSH", args.account,flush=True)
            console=d/"console.txt"
            deadline=time.monotonic()+540
            last=""
            while time.monotonic()<deadline and vm.poll() is None:
                text=console.read_text(errors="replace") if console.exists() else ""
                if "LAB_NO_UFW" in text:
                    raise RuntimeError("В образе нет UFW")
                if "LAB_UP" in text:
                    break
                lines = re.findall(r"(?:Ubuntu [0-9.]+ LTS|Debian GNU/Linux [0-9]+|Cloud-init v\.[^\r\n]{1,45} running '[a-z-]+'|Reached target [A-Za-z ]+)",text)
                if lines and lines[-1]!=last:
                    last=lines[-1]
                    print(last,flush=True)
                time.sleep(2)
            else:
                raise RuntimeError("Гостевая ОС не запустила стенд")
            allowed = set(re.findall(r"LAB_PUBLIC (\S+ \S+)",text))
            if args.ufw:
                need("LAB_UFW" in text, "UFW включён в тестовом образе Ubuntu")
            need(bool(allowed) and st.owns_listeners(vm,"127.0.0.1",22,9443), "порты принадлежат стенду")
            need(server.start(), "копия ПК на петле")
            prompts=["Ключ совпадает","Установить"]
            for attempt in range(3):
                try:
                    setup_wizard(d,vm,prompts,allowed,args.account)
                    break
                except Exception:
                    diagnostic(vm,d,args.account)
                    if not args.retry or attempt==2:
                        raise
                    server.stop()
                    print("Ожидание исправленной сборки на том же стенде",flush=True)
                    deadline=time.monotonic()+480
                    while not args.retry.is_file() and time.monotonic()<deadline:
                        time.sleep(2)
                    if not args.retry.is_file():
                        raise
                    shutil.copyfile(args.retry,server.exe)
                    args.retry.rename(args.retry.with_suffix(".used"+str(attempt)))
                    need(server.start(), "исправленная копия ПК на петле")
                    prompts=["Установить"]
            cfg=(d/"txt"/"vps.txt").read_text(encoding="utf-8-sig")
            need("port=9443\n" in cfg and "client_port=9443\n" in cfg and "browser=0" in cfg, "занятый порт 7443 пропущен")
            marker=re.search(r"отпечаток ключа этого компьютера ([A-Za-z0-9_-]{43})",st.read(str(d/"txt"/"start.txt")))
            need(bool(marker), "есть отпечаток тестового ПК")
            src=Path(st.ROOT)/"ryadom-android"/"src"/"ru"/"raketo4ka"/"ryadom"/"net"
            classes=d/"classes"
            classes.mkdir()
            sp.run(["javac","-encoding","UTF-8","-d",str(classes),*map(str,src.glob("*.java")),str(here/"WizardLogin.java")],check=True,timeout=50)
            step=check_login(d,marker[1],key)
            setup_wizard(d,vm,["Подключить ПК"],allowed,args.account)
            need((d/"txt"/"vps.txt").read_text(encoding="utf-8-sig")==cfg,"повтор сохранил ключи и настройки")
            check_login(d,marker[1],key,step)
            print("ИТОГ",args.image.name,"OK",flush=True)
        finally:
            server.stop()
            if vm.poll() is None:
                vm.kill()
            vm.wait(20)


def diagnostic(vm,d,account):
    # Читаем только журнал тестовой службы, только в госте с известным ключом.
    ssh = Path(st.KEYGEN).with_name("ssh.exe")
    service = d/"txt"/"vps"
    if not (service/"known_hosts").is_file() or not st.owns_listeners(vm,"127.0.0.1",22,9443):
        return
    cmd=[str(ssh),"-F","none","-T","-i",str(service/"id_ed25519"),"-o","BatchMode=yes",
         "-o","IdentityAgent=none","-o","IdentitiesOnly=yes","-o","StrictHostKeyChecking=yes",
         "-o","GlobalKnownHostsFile=none","-o",'UserKnownHostsFile="'+str(service/"known_hosts")+'"',
         account+"@127.0.0.1",("" if account=="root" else "sudo -n ")+
         "journalctl -o cat --no-pager -u ryadom-link.service -n 28"]
    data=sp.run(cmd,capture_output=True,timeout=45,stdin=sp.DEVNULL)
    print("Журнал systemd, код", data.returncode)
    for line in data.stdout.decode(errors="replace").splitlines():
        if not re.search("secret|password|key=|pin=|token",line,re.I):
            print(re.sub("[A-Za-z0-9/+_-]{32,}","...",line)[:180])


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    for option in ("exe","qemu","image"):
        parser.add_argument("--"+option,required=True,type=lambda p:Path(p).resolve(strict=True))
    parser.add_argument("--sha256",required=True)
    parser.add_argument("--retry",type=Path,help="При ошибке подождать новую локальную сборку для повтора на том же госте")
    parser.add_argument("--account",choices=["ubuntu","debian","root"],default="ubuntu",help="Учётная запись одноразовой ВМ")
    parser.add_argument("--ufw", action="store_true",help="Включить UFW в одноразовой гостевой системе")
    args = parser.parse_args()
    if "," in str(args.image):
        parser.error("В пути образа не должно быть запятых")
    main(args)
