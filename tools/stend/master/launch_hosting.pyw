import ctypes, hashlib, os, socket, subprocess, sys, tempfile, time
from ctypes import wintypes
from pathlib import Path
from tkinter import Tk, messagebox

root=Path(__file__).resolve().parents[3]
folder=root/"_workspace/vps/wizard30/hosting"
vm=Path(tempfile.gettempdir())/"ryadom-stend"/"vps27-debian12"
title="Проверка VPS"
verify=sys.argv[1:]==["--verify-hosting"]
check=verify or sys.argv[1:]==["--check"]
app=Tk()
app.withdraw()
app.title(title)
def stop(text):
    if check: raise RuntimeError(text)
    messagebox.showinfo(title,text,parent=app)
    sys.exit()

def existing_window():
    user=ctypes.WinDLL("user32",use_last_error=True)
    user.FindWindowW.restype=wintypes.HWND
    user.FindWindowW.argtypes=[wintypes.LPCWSTR,wintypes.LPCWSTR]
    for caption in ("Учебный VPS · Компьютер рядом","Компьютер рядом · Свой сервер"):
        handle=user.FindWindowW(None,caption)
        if handle:
            return user,wintypes.HWND(handle)
    return None

kernel=ctypes.WinDLL("kernel32",use_last_error=True)
kernel.CreateMutexW.restype=ctypes.c_void_p
lock=kernel.CreateMutexW(None,False,"Local\\RyadomLocalUbuntuWizard30")
if not lock:
    stop("Не удалось проверить, запущен ли стенд.")
if ctypes.get_last_error()==183:
    current=existing_window()
    if current and not check:
        user,handle=current
        if user.IsIconic(handle): user.ShowWindowAsync(handle,9)  # SW_RESTORE
        if user.SetForegroundWindow(handle): sys.exit()
        user.FlashWindow(handle,True)
        sys.exit()
    stop("Учебная Ubuntu загружается. Когда она будет готова, откроется окно «Учебный VPS · Компьютер рядом».")
for port,kind in [(22,1),(9443,1),(18879,1),(18880,2)]:
    try:
        with socket.socket(socket.AF_INET,kind) as s:
            s.bind(("127.0.0.1",port))
    except OSError:
        stop(f"Локальный порт {port} уже занят. Проверь, открыт ли мастер.")
qemu=vm/"portable"/"qemu-system-x86_64.exe"
lib=vm/"lib.zip"
image=vm/"noble-server-cloudimg-amd64.img"
for path,expected in [(qemu,"C685BE563D0E139596A8AA9DDB6BE7236E205AB104B89A69A7798D1B319D11BC"),(lib,"C45D8B18B49A9845E1548C697441632DBD87B29F20ECEE819837577F11724A77")]:
    if not path.exists() or hashlib.sha256(path.read_bytes()).hexdigest().upper()!=expected:
        stop("Нужно восстановить файлы учебной Ubuntu.")
if not (folder/"PC.exe").exists() or not (folder/"FirstRun.exe").exists(): stop("Не найдена сборка учебного приложения.")
if not image.exists(): stop("Образ Ubuntu удалён из временной папки. Нужно восстановить стенд.")
cmd=[Path(sys.executable).with_name("python.exe"),"-X","utf8","-u",root/"tools/stend/master/first_run.py","--novice","--exe",folder/"PC.exe","--launcher",folder/"FirstRun.exe","--image",image,"--qemu",qemu,"--sha256","8b30889c4dd7210ebb9a875fb57ea0a678064afcbeea2c73fc921352dacf8757"]
if verify: cmd.append("--verify-hosting")
elif check: cmd.append("--check")
log=folder/time.strftime(("verify-" if verify else "check-" if check else "start-")+"%Y%m%d-%H%M%S.log")
with log.open("wb") as out:
    proc=subprocess.Popen(cmd,cwd=root,stdout=out,stderr=out,stdin=subprocess.DEVNULL,creationflags=subprocess.CREATE_NO_WINDOW,env=dict(os.environ,PYTHONPATH=str(lib)))
# В браузере открывается только личный кабинет. Приложение само покажет QR.
rc=proc.wait()
if rc:
    lines=log.read_text(encoding="utf-8",errors="replace")
    if "Время сеанса вышло" in lines: stop("Учебный час завершён. Чтобы начать заново, откройте «Проверка VPS».")
    stop("Запуск прерван. Журнал проверки — "+log.name)

