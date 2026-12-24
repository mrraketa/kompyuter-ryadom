"""Реальный клиент ПК и relay.py, локальный имитатор SSH. Только 127.0.0.1."""
import base64
import hashlib
import importlib.util
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time
import urllib.parse

here = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("stand", here / "proverka-mastera.py")
st = importlib.util.module_from_spec(spec)
spec.loader.exec_module(st)
st.PC_PORT = st.CL_PORT = 9443


def need(ok, text):
    if not ok:
        raise RuntimeError(text)
    print("OK", text, flush=True)


def state():
    code, content = st.req("GET", "/test-master")
    assert code == 200
    return st.parse(content)


def attempt(password, answers):
    data = {"ip": "root@127.0.0.1"}
    if password is not None:
        data["pass"] = password
    code, result = st.req("POST", "/test-master?guided=1", urllib.parse.urlencode(data))
    need(code == 200 and result.strip() == "ok", "начата проверка")
    end = time.monotonic() + 60
    seen = []
    while time.monotonic() < end:
        s = state()
        if s["result"] != "run":
            need(len(seen) == len(answers), "ожидаемые подтверждения")
            return s
        q = s.get("confirm")
        if q and q not in seen:
            seen.append(q)
            if len(seen) > len(answers):
                raise RuntimeError("лишнее подтверждение " + q)
            expected, answer = answers[len(seen)-1]
            need(q == expected, "вопрос «" + expected + "»")
            if q == "Ключ совпадает":
                need("askpass-present=yes" not in st.read(log), "до сверки ключа пароль не передавался")
            assert st.req("POST", "/test-master?answer=" + answer, "")[0] == 200
        time.sleep(.12)
    raise RuntimeError("не завершено за минуту")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    base = Path(tempfile.gettempdir()) / "ryadom-stend"
    base.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base, prefix="wizard-") as d:
        folder = Path(d)
        fake, server, txt = folder/"fake", folder/"server", folder/"txt"
        log = str(fake/"fixture.log")
        exe = st.copy_server(str(Path(sys.argv[1]).resolve()), d)
        need(st.build_fake(str(fake)), "подставной SSH")
        srv = st.Srv(exe, str(fake))
        pw = "RyadomFixturePw-" + secrets.token_hex(16)
        relay, pin, sec, _ = st.start_relay(str(folder/"relay"), "127.0.0.1", 9443)
        def setup(scenario):
            st.fake_cfg(str(fake), str(server), log, scenario, pin, sec, hashlib.sha256(pw.encode()).hexdigest())
        try:
            setup("ok")
            need(srv.start(), "изолированная копия на петле")
            confirm = "Ключ совпадает"
            install = "Установить"
            cfg = txt/"vps.txt"
            s = attempt(pw, [(confirm, "no")])
            need(s["result"] == "fail" and not cfg.exists() and not (txt/"vps"/"known_hosts").exists(), "отказ от ключа")
            s = attempt(pw, [(confirm, "yes"), (install, "no")])
            need(s["result"] == "fail" and "wizard install" not in st.read(log) and not cfg.exists(), "проба без установки")
            for case in ("busy", "badport", "wrongpass", "hostkey", "changed", "badpkgs"):
                setup(case)
                s = attempt("bad" if case == "wrongpass" else pw, [(install, "yes")] if case == "changed" else [])
                need(s["result"] == "fail" and not cfg.exists() and s["ready"] == "0", case + " без сохранения")
            pkg = "Добавить пакеты"
            setup("pkgdecline")
            s = attempt(pw, [(pkg,"no")])
            need(s["result"] == "fail" and "wizard packages" not in st.read(log) and not cfg.exists(), "отказ не устанавливает пакеты")
            for case in ("pkgfail", "pkgagain", "pkgcancel"):
                setup(case)
                offset = len(st.read(log))
                s = attempt(pw, [(pkg, "yes")] + ([(install,"no")] if case == "pkgcancel" else []))
                need(s["result"] == "fail" and not cfg.exists() and "wizard install" not in st.read(log)[offset:], case + " без установки службы")
            setup("pkgok")
            s = attempt(pw, [(pkg, "yes"), (install, "yes")])
            if s["result"] != "ok":
                print("step", s.get("kind"), s.get("error","")[:130])
            need(s["result"] == "ok" and s["ready"] == "1" and s["step"] == "5", "ПК подтвердил путь через один порт")
            c = cfg.read_text(encoding="utf-8-sig")
            need("port=9443\n" in c and "client_port=9443\n" in c and "browser=0" in c, "один порт, без браузера")
            need("secret=" + sec in c and "pin=" + pin in c, "правильный адресат")
            marker = re.search(r"отпечаток ключа этого компьютера ([A-Za-z0-9_-]{43})", st.read(str(txt/"start.txt")))
            need(bool(marker), "ключ тестовой копии ПК найден")
            src = Path(st.ROOT)/"ryadom-android"/"src"/"ru"/"raketo4ka"/"ryadom"/"net"
            classes = folder/"classes"
            classes.mkdir()
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(classes),
                            *map(str, src.glob("*.java")), str(here/"WizardLogin.java")], check=True, timeout=40)
            auth = subprocess.run(["java", "-Dryadom.test.ephemeral=true", "-cp", str(classes), "WizardLogin", "--pin"],
                                  input=(marker[1]+"\n").encode(), cwd=d, capture_output=True, timeout=35)
            need(auth.returncode == 0 and b"accepted" in auth.stdout, "Android вошёл по тестовому коду и получил /stat 200")
            before = cfg.stat().st_mtime_ns
            setup("recover")
            s = attempt(pw, [("Подключить ПК", "yes")])
            need(s["result"] == "ok" and before == cfg.stat().st_mtime_ns, "повтор без переустановки")
            setup("stopped")
            s = attempt(pw, [("Запустить службу", "yes")])
            need(s["result"] == "ok" and before == cfg.stat().st_mtime_ns, "возобновление с прежними данными")
            setup("busy")
            s = attempt(pw, [])
            need(s["result"] == "fail" and before == cfg.stat().st_mtime_ns, "сбой не изменяет предыдущую настройку")
            st.check_link(str(cfg), log, "ok")
            need(not st.fails, "повторная проверка без входа на сервер")
            inputs = [f.read_text(encoding="utf-8") for f in server.glob("stdin-*.txt")]
            received = [x for x in inputs if "RYADOM_FILE" in x]
            need(len(received) == 2 and all("authorized_keys" not in x and "sshd_config" not in x for x in inputs), "без записи в SSH")
            script = received[-1].split("|| fail badcopy\n",1)[1].split("\nRYADOM_FILE\n",1)[0]
            need(base64.b64decode(script) == (Path(st.ROOT) / "vps/relay.py").read_bytes(), "передан действующий relay.py")
            need(all(pw.encode() not in f.read_bytes() for f in folder.rglob("*") if f.is_file() and f.suffix == ".txt"), "пароль не записан")
            need(sec not in st.read(str(txt/"start.txt")) and sec not in st.read(log), "секрет не попал в журнал")
            if len(sys.argv)>2:
                import shutil
                srv.stop()
                with st.reserve("127.0.0.1",18879), st.reserve("127.0.0.1",18880,st.socket.SOCK_DGRAM):
                    pass
                launcher=shutil.copyfile(Path(sys.argv[2]).resolve(),folder/"FirstRun.exe")
                start_calls=len(st.calls(log))
                with subprocess.Popen([str(launcher),"--check-auto"],cwd=d,stdin=subprocess.PIPE,
                                      stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL) as auto:
                    try:
                        auto.communicate(input=b"\n\n",timeout=30)
                    except subprocess.TimeoutExpired:
                        auto.kill()
                        raise
                need(auto.returncode==0 and "auto-check OK" in st.read(str(folder/"progress.txt")),
                     "после запуска копии мастер проверил сохранённый VPS без нажатий")
                need(before==cfg.stat().st_mtime_ns and len(st.calls(log))==start_calls,
                     "автопроверка без SSH и перезаписи настроек")
            print("ИТОГ: мастер прошёл проверку")
        finally:
            srv.stop()
            st.stop_relay(relay)
