"""Проверка сценария одного порта в Git Bash. Не запускает systemd, SSH или UFW."""
import base64
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile

root = Path(__file__).resolve().parents[3]
bash = r"C:\Program Files\Git\bin\bash.exe"
script = (root / "vps/wizard.sh").read_text(encoding="utf-8")
relay = (root / "vps/relay.py").read_bytes()
payload = base64.encodebytes(relay).decode()
sha = hashlib.sha256(relay).hexdigest()
# Только временная папка. Макеты системных инструментов ниже подменяют команды.
body = (script.replace("/opt/ryadom-link", "./files").replace("/etc/systemd/system/ryadom-link.service", "./unit.service")
        .replace("/run/systemd/system", ".").replace("/usr/bin/python3", "python")
        .replace("[ -d /opt ] || mkdir -m 755 /opt", "true")
        .replace('[ -x "$1" ]', 'fixture_python').replace('[ ! -x "$python" ]', '! fixture_python')
        .replace("export PATH=/usr/sbin:/usr/bin:/sbin:/bin", "")
        .replace("stat -c %u:%a", "stat_fixture"))
assert "/opt" not in body and "/etc/" not in body
mock = """
id() { echo 0; }
stat_fixture() { echo 0:700; }
fixture_python() { [[ $case_name != minimal* && $case_name != dnf* ]]; }
command() {
    if [ "$1" = -v ]; then
        case "$2" in
            apt-get) [[ $case_name != dnf* && $case_name != unknown ]]; return ;;
            dnf) [[ $case_name = dnf* ]]; return ;;
            ss) [[ $case_name != minimal* && $case_name != dnf* && $case_name != unknown && $case_name != noss ]]; return ;;
            openssl) [[ $case_name != minimal* && $case_name != dnf* ]]; return ;;
        esac
    fi
    builtin command "$@"
}
apt-get() {
    echo "apt-get $*" >> packages.log
    [[ $* = *update* && $case_name = minimalrepo ]] && return 1
    [[ $* = *install* && $case_name = minimalfail ]] && return 1
    return 0
}
dnf() { echo "dnf $*" >> packages.log; }
ss() {
    if [[ $* = *ltnp* ]]; then echo 'LISTEN users:(("python",pid=415,fd=3))'
    elif [[ $case_name = busy || $case_name = stoppedbusy || $* = *:7443 ]]; then echo busy; fi
}
ufw() {
    if [ "$1" = status ]; then
        if [ "$case_name" = inactive ]; then echo 'Status: inactive'
        elif [ "$case_name" = rules ]; then printf 'Status: active\\n9443/tcp DENY Anywhere\\n'
        else echo 'Status: active'; fi
    else
        echo "$*" >> fw-actions
        if [ "$case_name" = fwfail ]; then return 1; fi
        echo "Rule added"
    fi
}
systemctl() {
    case "$1" in
      --version) echo "systemd 249" ;;
      show) if [[ $* = *LoadState* ]]; then echo not-found
            elif [[ $* = *FragmentPath* ]]; then echo ./unit.service
            elif [[ $* = *DropInPaths* ]]; then if [[ $case_name = stoppedmodified ]]; then echo dropin; fi
            else echo 415; fi ;;
      is-active) [[ $case_name != stopped* ]] ;;
      restart) echo "$*" >> services; [[ $case_name != upgradefail ]] ;;
      start) echo "$*" >> services; [[ $case_name != stoppedfail ]] ;;
      enable) echo "$*" >> services; [ "$case_name" != servicefail ] ;;
      daemon-reload|disable) echo "$*" >> services ;;
      *) return 2 ;;
    esac
}
"""
files = """ryadom_files() {
base64 -d > "$base/relay.py" <<'RYADOM_FILE' || fail badcopy
""" + payload + """RYADOM_FILE
(cd "$base" && sha256sum -c --quiet) <<'RYADOM_SUM' || fail badcopy
""" + sha + """  relay.py
RYADOM_SUM
}
"""


def run(mode="check", case="normal", fw="ufw", present="no", error=None, owner="a"*32, packages=""):
    header = f"owner={owner}\ncase_name={case}\nrequested={mode}\napproved_fw={fw}\napproved_present={present}\napproved_packages={packages}\n"
    if mode == "check":
        text = body.split("# PACKAGES_ONLY\n")[0]
        assert not any(x in text for x in ("systemctl enable", "mkdir ", "apt-get -", "dnf -", "systemctl start"))
    elif mode == "packages":
        text = body.split("# INSTALL_ONLY\n")[0]
        assert "systemctl enable" not in text and "mkdir " not in text
    else:
        text = (files if present in ("no", "upgrade") else "") + body
    env = dict(os.environ, MSYS2_ARG_CONV_EXCL="/CN=")
    data = subprocess.run([bash, "--noprofile", "--norc", "-s"], cwd=work, env=env,
                          input=(header + mock + text).encode(), capture_output=True, timeout=20)
    if error is None and data.returncode or error and (not data.returncode or ("RYADOM_ERR " + error).encode() not in data.stderr):
        print("Unexpected", mode, case, data.returncode, data.stderr.decode(errors="replace")[-250:])
        raise RuntimeError("wrong result")
    print("OK", mode, case, error or "success")
    return dict(x.split("=", 1) for x in data.stdout.decode().splitlines() if x.startswith(("RYADOM_", "RELAY_")))


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="ryadom-test-sh-") as folder:
        work = Path(folder)
        for case, fw in [("normal","ufw"), ("rules","manual"), ("inactive","manual")]:
            assert run(case=case) == dict(RYADOM_PORT="9443", RYADOM_FIREWALL=fw, RYADOM_PRESENT="no")
        run(case="busy", error="busy")
        run("7443", error="changed")
        run("9443", "inactive", error="changed")
        apt = "apt:python3,openssl,iproute2"
        dnf = "dnf:python3.11,openssl,iproute"
        for case, plan in [("minimal",apt), ("dnf",dnf), ("noss","apt:iproute2")]:
            assert run(case=case) == dict(RYADOM_PACKAGES=plan)
        run(case="unknown", error="packages-unsupported")
        run("packages", "minimal", packages=dnf, error="changed")
        run("packages", "normal", packages=apt, error="changed")
        run("9443", "minimal", error="changed")
        assert not list(work.iterdir())
        for case, plan in [("minimal",apt), ("dnf",dnf), ("noss","apt:iproute2")]:
            assert run("packages",case,packages=plan) == dict(RYADOM_INSTALLED="ok")
            pkglog = work/"packages.log"
            cmds = pkglog.read_text().splitlines()
            assert cmds[-1].endswith("install " + plan.split(":")[1].replace(",", " "))
            assert not any(" upgrade" in x or " remove" in x for x in cmds)
            pkglog.unlink()
            assert not list(work.iterdir())
        run("packages", "minimalrepo", packages=apt, error="repository")
        run("packages", "minimalfail", packages=apt, error="packages")
        for case, reason in [("servicefail","service"), ("fwfail","firewall")]:
            run("9443", case, error=reason)
            assert not (work/"files").exists() and not (work/"unit.service").exists()
        data = run("9443")
        assert len(data["RELAY_PIN"]) == 43 and len(data["RELAY_SECRET"]) == 64
        assert (work/"files"/"relay.py").read_bytes() == relay
        unit = (work/"unit.service").read_text()
        assert "%d/" not in unit
        assert "ExecStart=python -IB ${CREDENTIALS_DIRECTORY}/relay.py --config ${CREDENTIALS_DIRECTORY}/relay.json" in unit
        assert "DynamicUser=yes" in unit and "NoNewPrivileges=yes" in unit
        conf = json.loads((work/"files"/"relay.json").read_text())
        assert conf["pc_port"] == conf["client_port"] == 9443 and not conf["browser"]
        for f in ("services","fw-actions"):
            assert "7443" not in (work/f).read_text()
        before = [(work/f).read_bytes() for f in ("services","fw-actions")]
        run(owner=secrets.token_hex(16), error="occupied")
        assert run(case="stopped")["RYADOM_PRESENT"] == "stopped"
        run(case="stoppedbusy", error="port-taken")
        run(case="stoppedmodified", error="occupied")
        run("9443", "stopped", fw="keep", present="yes", error="changed")
        run("9443", "normal", fw="keep", present="stopped", error="changed")
        assert run()["RYADOM_PRESENT"] == "yes"
        assert run("9443", fw="keep", present="yes") == data
        assert before == [(work/f).read_bytes() for f in ("services","fw-actions")]
        print("OK idempotent")
        assert run("9443", "stopped", fw="keep", present="stopped") == data
        assert (work/"services").read_text().splitlines()[-1] == "start ryadom-link.service"
        assert before[1] == (work/"fw-actions").read_bytes()
        run("9443", "stoppedfail", fw="keep", present="stopped", error="service")
        assert run("9443", fw="keep", present="yes") == data
        print("OK restart")
        # Моделируем прежний экземпляр с теми же ключами.
        oldunit = "\n".join(l for l in unit.splitlines() if not l.startswith("StateDirectory")) + "\n"
        for file in (work/"files/unit",work/"unit.service"):
            file.write_bytes(oldunit.encode())
        (work/"files/relay.py").write_bytes(b"# old")
        assert run()["RYADOM_PRESENT"] == "upgrade"
        run("9443", "upgradefail", fw="keep", present="upgrade", error="service")
        assert (work/"files/relay.py").read_bytes() == b"# old"
        assert (work/"unit.service").read_bytes() == oldunit.encode()
        assert run("9443", fw="keep", present="upgrade") == data
        assert (work/"files/relay.py").read_bytes() == relay
        assert run()["RYADOM_PRESENT"] == "yes"
        assert before[1] == (work/"fw-actions").read_bytes()
        print("OK upgrade and rollback")
