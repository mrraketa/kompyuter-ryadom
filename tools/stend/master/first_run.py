"""Ручной прогон мастера на локальной Ubuntu. Никаких данных рабочего ПК."""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess as sp
import sys
import tempfile
import time
import provider

here=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location("vm_lab", here/"proverka-ubuntu.py")
lab=importlib.util.module_from_spec(spec)
spec.loader.exec_module(lab)
st=lab.st

# ffmpeg 9.0.1 essentials, только бинарный файл. Настройки рабочего ПК не копируем.
FFMPEG_SHA256="72a489eccd008c2ec2c0a5856c5c75bc3d8bbfa90166c4566865c246445e6aa3"

def prepare_video(d, source):
    target=d/"program"/"ffmpeg.exe"
    try:
        if not source.is_file(): return False
        temp=target.with_suffix(".part")
        shutil.copyfile(source,temp)
        with temp.open("rb") as f:
            if hashlib.file_digest(f,"sha256").hexdigest()!=FFMPEG_SHA256:
                return False
        temp.replace(target)
        return True
    except OSError:
        return False

def prepare_android(d, published):
    # Тот же канал, что у домашнего ПК. Не брать черновики из out и файлы txt.
    # Папка сеанса всегда новая. Пару открываем клиенту только целиком.
    try:
        raw=(published/"ryadom.json").read_bytes()
        info=json.loads(raw)
        if not isinstance(info,dict) or info.get("url")!="/app.apk" or not info.get("name"):
            return None
        if type(info.get("code")) is not int or info["code"]<1:
            return None
        pending=d/"android-pending"
        pending.mkdir()
        apk=pending/"ryadom.apk"
        shutil.copyfile(published/"ryadom.apk",apk)
        if apk.stat().st_size!=info.get("size") or not info["size"] or (published/"ryadom.json").read_bytes()!=raw:
            return None
        (pending/"ryadom.json").write_bytes(raw)
        pending.rename(d/"app")
        return info["code"]
    except (OSError,ValueError):
        return None

def start(d, args, password, keys):
    st.copy_server(str(args.exe),str(d))
    if args.novice and not args.check:
        pc=Path.home()/"Desktop"/"Телефон на экране"
        android=prepare_android(d,pc/"app")
        print("Обновление Android:",android or "нет готового пакета")
        ffmpeg=pc/"program"/"ffmpeg.exe"
        ready=prepare_video(d,ffmpeg)
        print("Видео: "+("ffmpeg 9.0.1" if ready else "запасной JPEG без звука"))
    target=shutil.copyfile(args.launcher,d/"FirstRun.exe")
    env={k:v for k,v in os.environ.items() if k.upper() in
         ("SYSTEMROOT","WINDIR","COMSPEC","PATH","PATHEXT","TEMP","TMP","USERPROFILE","LOCALAPPDATA","APPDATA","PROGRAMDATA","PROGRAMFILES","PROGRAMFILES(X86)","PROCESSOR_ARCHITECTURE","HOMEPATH","HOMEDRIVE")}
    mode="--hosting" if args.novice else "--lab"
    if args.verify_hosting:
        mode="--verify-hosting"
    if args.check:
        mode="--check-hosting" if args.novice else "--check"
    duration=30 if args.check else 270 if args.verify_hosting else 3600
    end=time.monotonic()+duration
    env["RYADOM_LAB_UNTIL"]=str(int(time.time()+duration))
    proc=sp.Popen([str(target),mode],cwd=d,env=env,
                  stdin=sp.PIPE,stdout=sp.DEVNULL,stderr=sp.DEVNULL)
    proc.stdin.write((password+"\n"+"|".join(sorted(keys))+"\n").encode("ascii"))
    proc.stdin.close()
    return proc,end


def android_check(d,vm,secret,previous,endpoint=None):
    # Подтверждаем вход исключительно в копию приложения через порт локальной ВМ.
    if not st.owns_listeners(vm,"127.0.0.1",22,9443):
        raise RuntimeError("Стенд остановлен")
    log=st.read(str(d/"txt"/"start.txt"))
    key=re.search(r"отпечаток ключа этого компьютера ([A-Za-z0-9_-]{43})",log)
    if not key or "client_port=9443\n" not in st.read(str(d/"txt"/"vps.txt")):
        raise RuntimeError("Временный сервер ещё не готов")
    return lab.check_login(d,key[1],secret,previous,endpoint)

class GuestTimerError(RuntimeError): pass

def wait_for_guest(d, vm):
    end=time.monotonic()+500
    console=d/"console.txt"
    previous=""
    while time.monotonic()<end and vm.poll() is None:
        text=console.read_text(errors="replace") if console.exists() else ""
        if "Kernel panic" in text:
            if "IO-APIC + timer" in text:
                raise GuestTimerError("Сбой таймера Ubuntu")
            raise RuntimeError("Ошибка ядра Ubuntu")
        if "LAB_UP" in text:
            keys=set(re.findall(r"LAB_PUBLIC (\S+ \S+)",text))
            lab.need(keys and "LAB_UFW" in text and st.owns_listeners(vm,"127.0.0.1",22,9443),"Ubuntu готова, SSH и ретранслятор на локальных портах")
            return keys
        progress=re.findall(r"Ubuntu [0-9.]+ LTS|Cloud-init v\.[^\r\n]{1,45} running '[a-z-]+'",text)
        if progress and previous!=progress[-1]:
            previous=progress[-1]
            print(previous,flush=True)
        time.sleep(2)
    raise RuntimeError("Ubuntu не загрузилась")

def run(args):
    if args.check:
        # Быстрая проверка должна ловить и сбои, которые раньше проявлялись
        # лишь после загрузки гостя при запуске из Проводника.
        sp.run([sys.executable,"-X","utf8",str(here/"test_listeners.py")],check=True,timeout=20)
    root=Path(tempfile.gettempdir())/"ryadom-stend"
    root.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=root,prefix="wizard-") as tmp:
        d=Path(tmp)
        classes=d/"classes"
        classes.mkdir()
        src=Path(st.ROOT)/"ryadom-android"/"src"/"ru"/"raketo4ka"/"ryadom"/"net"
        sp.run(["javac","-encoding","UTF-8","-d",str(classes),*map(str,src.glob("*.java")),str(here/"WizardLogin.java")],check=True,timeout=50)
        vm=app=site=bridge=None
        try:
            password=secrets.token_urlsafe(22)
            keys=set()
            if not args.check:
                if "," in str(args.image):
                    raise ValueError("Недопустимый путь")
                with args.image.open("rb") as f:
                    lab.need(hashlib.file_digest(f,"sha256").hexdigest()==args.sha256.lower(),"Образ Ubuntu проверен")
                digest=sp.run([st.OPENSSL,"passwd","-6","-stdin"],input=(password+"\n").encode(),
                              check=True,capture_output=True,timeout=10).stdout.decode("ascii").strip()
                lab.prepare(d,True,local_hash=digest)
                if args.novice:
                    # В обычном сценарии хостер выдал только пароль. Копия программы
                    # не должна войти готовым ключом от автоматического стенда.
                    for name in ("id_ed25519","id_ed25519.pub"):
                        (d/"txt"/"vps"/name).rename(d/("fixture-"+name))
                secret=lab.setup_auth(d)
                previous=-1
                vm=lab.run_vm(args,d)
                if args.novice and not args.verify_hosting:
                    site=provider.Provider()
                    site.show()
                    print("Личный кабинет открыт",flush=True)
                try:
                    keys=wait_for_guest(d,vm)
                except GuestTimerError:
                    vm.kill()
                    vm.wait(10)
                    (d/"console.txt").unlink(missing_ok=True)
                    print("Повторный запуск Ubuntu с виртуальным таймером",flush=True)
                    vm=lab.run_vm(args,d,virtual_clock=True)
                    keys=wait_for_guest(d,vm)
            app,end=start(d,args,password,keys)
            log=d/"progress.txt"
            seen=0
            while time.monotonic()<end:
                if site and app.poll() is None and site.requested_wizard():
                    (d/"open.wizard").touch()
                if site and (d/"open.host").exists():
                    (d/"open.host").unlink()
                    site.show()
                if log.exists():
                    lines=log.read_text(encoding="utf-8-sig").splitlines()
                    for line in lines[seen:]:
                        print(line,flush=True)
                        if line.endswith("fixture port 9443 OK") and site:
                            site.publish(password,keys)
                        if line.endswith("step 1") and args.verify_hosting:
                            lab.need(st.owns_listeners(app,"127.0.0.1",18879),"локальная копия ПК")
                            st.PORT=18879
                            for path in ("/auth", "/login", "/ws", "/wsv", "/wsa", "/wsm", "/stat"):
                                lab.need(st.req("GET",path)[0]==403,"закрыт прямой доступ "+path)
                            print("Прямой вход, видео, звук и управление закрыты",flush=True)
                            lab.setup_wizard(d,vm,["Ключ совпадает","Установить"],keys,"ubuntu",password)
                            (d/"verify.done").touch()
                        if " step " in line and bridge:
                            bridge.close()
                            bridge=None
                            (d/"wifi.ready").unlink(missing_ok=True)
                        if line.endswith("step 5") and app.poll() is None and vm:
                            try:
                                if vm.poll() is not None: raise RuntimeError("Ubuntu остановлена")
                                if args.novice:
                                    bridge=provider.Bridge(provider.home_network())
                                    print("Временный порт домашней сети готов",flush=True)
                                previous=android_check(d,vm,secret,previous,bridge.endpoint if bridge else None)
                                ok=True
                            except (OSError,sp.SubprocessError,RuntimeError,AssertionError,ValueError) as exc:
                                print("Проверка подключения:",type(exc).__name__,flush=True)
                                if bridge: bridge.close()
                                bridge=None
                                ok=False
                            if args.novice:
                                if ok:
                                    (d/"wifi.failed").unlink(missing_ok=True)
                                    (d/"wifi.ready").write_text(bridge.endpoint,encoding="ascii")
                                else:
                                    (d/"wifi.failed").touch()
                                    if args.verify_hosting: raise RuntimeError("Wi-Fi")
                            (d/("android.failed" if ok else "android.ok")).unlink(missing_ok=True)
                            (d/("android.ok" if ok else "android.failed")).touch()
                            print("Вход клиента Android " + ("подтверждён" if ok else "не подтверждён"),flush=True)
                    seen=len(lines)
                if app.poll() is not None:
                    if app.returncode or not seen:
                        raise RuntimeError("Окно завершилось с кодом "+str(app.returncode))
                    if args.verify_hosting:
                        lab.need((d/"qr.png").is_file(),"QR в окне приложения")
                        shutil.copyfile(d/"qr.png",args.launcher.parent/"verified-qr.png")
                    break
                if vm and vm.poll() is not None:
                    raise RuntimeError("Ubuntu остановлена")
                time.sleep(.5)
            else:
                raise TimeoutError("Время сеанса вышло")
        finally:
            if bridge: bridge.close()
            if site: site.close()
            for p in (app,vm):
                if p:
                    if p.poll() is None: p.kill()
                    p.wait(10)
            time.sleep(1)

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    for flag in ("exe","launcher","qemu","image"):
        parser.add_argument("--"+flag,required=True,type=lambda s:Path(s).resolve(strict=True))
    parser.add_argument("--sha256",required=True)
    parser.add_argument("--check",action="store_true")
    parser.add_argument("--novice",action="store_true",help="Отдельный кабинет хостера и окно приложения")
    parser.add_argument("--verify-hosting",action="store_true",help="Автопроверка на одноразовой Ubuntu без открытия окон")
    args=parser.parse_args()
    if args.verify_hosting: args.novice=True
    run(args)
