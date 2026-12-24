// Подставной ssh.exe для проверки мастера «Свой сервер» (tools\stend\master\proverka-mastera.py).
// Никуда не подключается. Изображает свежий VPS с Ubuntu: пускает по ключу или по паролю
// (пароль берёт так же, как настоящий ssh, — запуском SSH_ASKPASS с текстом вопроса) и
// ИСПОЛНЯЕТ присланные программой сценарии настоящим bash (Git для Windows) в песочнице:
//   - сценарий ключа — с HOME = <server>\home: authorized_keys пишет сам сценарий программы;
//   - сценарий настройки — с /root/ryadom-setup → <server>\root-ryadom-setup и заглушками id,
//     systemctl, apt-get, python3, df (как на сервере сценария); файлы раскладывает, сверяет
//     и перекладывает из .new сам сценарий программы. Сам setup.sh не запускается: вызов
//     `bash .../setup.sh …` перехватывает функция bash и зовёт эту же подставу с --setup-emul,
//     а та отвечает так, как ответил бы setup.sh, — включая ошибки.
// Настройки — poddelka.txt рядом с exe (строки ключ=значение):
//   scenario   ok | timeout | refused | noresolve | reset | denied | hostkey | notroot | noos |
//              nospace | nopython | aptlock | servicefail | badcopy | noreply | wrongpass | nopassword
//   pin, secret      — что «напечатает» setup.sh (RELAY_PIN / RELAY_SECRET)
//   pass_sha256      — SHA-256 (hex) верного пароля root; сам пароль подстава не знает
//   server           — папка «сервера»: home\.ssh\authorized_keys, root-ryadom-setup\, отметки
//   log              — журнал вызовов: командная строка и ВСЁ окружение процесса ssh (пароль
//                      искать в нём), про askpass — только «верный/неверный» и длина
//   bash             — bash.exe из Git для Windows
// Сборка: csc /nologo /target:exe /out:ssh.exe poddelka-ssh.cs (делает proverka-mastera.py).
using System;
using System.Collections;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Text.RegularExpressions;

static class Poddelka
{
    static readonly Dictionary<string, string> cfg = new Dictionary<string, string>();
    static readonly Dictionary<string, string> opt = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
    static readonly StringBuilder log = new StringBuilder();
    static string server, scenario, me, host = "", user = "root", keyFile = "";
    static int call;
    static Stream stdout, stderr;

    static string AuthKeys { get { return Path.Combine(Path.Combine(Path.Combine(server, "home"), ".ssh"), "authorized_keys"); } }

    static int Main(string[] argv)
    {
        stdout = Console.OpenStandardOutput();
        stderr = Console.OpenStandardError();
        me = System.Reflection.Assembly.GetEntryAssembly().Location;
        foreach (string ln in File.ReadAllLines(Path.Combine(Path.GetDirectoryName(me), "poddelka.txt"), Encoding.UTF8))
        {
            int e = ln.IndexOf('=');
            if (e > 0) cfg[ln.Substring(0, e).Trim()] = ln.Substring(e + 1).Trim();
        }
        server = Get("server");
        scenario = Get("scenario");
        Directory.CreateDirectory(server);
        if (scenario == "pausekeygen" && Path.GetFileName(me) == "ssh-keygen.exe")
            return FakeKeygen(argv);
        if (argv.Length > 0 && argv[0] == "--setup-emul") return SetupEmul(argv);
        call = Next();
        Log("==== вызов " + call + " (сценарий " + scenario + ")");
        Log("cmdline: " + Environment.CommandLine);
        // Для проверки достаточно признаков. Ни значения переменных, ни имя канала
        // в журнал не пишем. Метка есть только у искусственных паролей стенда.
        bool leaked = false;
        foreach (DictionaryEntry de in Environment.GetEnvironmentVariables())
            if ((de.Key + "=" + de.Value).Contains("RyadomFixturePw-")) leaked = true;
        Log("fixture-password-in-env=" + (leaked ? "yes" : "no"));
        Log("askpass-present=" + (Environment.GetEnvironmentVariable("SSH_ASKPASS") != null ? "yes" : "no"));
        Log("askpass-forced=" + (Environment.GetEnvironmentVariable("SSH_ASKPASS_REQUIRE") == "force" ? "yes" : "no"));
        Log("askpass-pipe=" + (Regex.IsMatch(Environment.GetEnvironmentVariable("RYADOM_ASKPASS") ?? "",
                                          "^ryadom-askpass-[0-9a-f]{32}$") ? "yes" : "no"));
        int rc;
        try { rc = Run(argv); }
        catch (Exception ex) { Log("сбой подставы: " + ex); rc = 254; }
        Log("rc=" + rc);
        try { File.AppendAllText(Get("log"), log.ToString(), new UTF8Encoding(false)); } catch { }
        stdout.Flush(); stderr.Flush();
        return rc;
    }

    static string Get(string k) { string v; return cfg.TryGetValue(k, out v) ? v : ""; }
    static void Log(string s) { log.Append(s).Append("\r\n"); }
    static void Out(string s) { byte[] b = Encoding.UTF8.GetBytes(s + "\n"); lock (stdout) { stdout.Write(b, 0, b.Length); stdout.Flush(); } }
    static void Err(string s) { byte[] b = Encoding.UTF8.GetBytes(s + "\n"); lock (stderr) { stderr.Write(b, 0, b.Length); stderr.Flush(); } }

    // Только в чистой копии теста отмены. Пишем заглушки строго в её txt\vps.
    static int FakeKeygen(string[] args)
    {
        string key = Path.Combine(server, "txt", "vps", "id_ed25519");
        if (Array.IndexOf(args, "-l") >= 0) { Out("256 SHA256:fixture (ED25519)"); return 0; }
        if (Array.IndexOf(args, "-t") < 0 || Array.IndexOf(args, key) < 0) return 126;
        File.WriteAllText(Path.Combine(server, "keygen-wait"), "1");
        string go = Path.Combine(server, "keygen-go");
        for (int i = 0; i < 200 && !File.Exists(go); i++) System.Threading.Thread.Sleep(100);
        if (!File.Exists(go)) return 126;
        File.WriteAllText(key, "fixture");
        File.WriteAllText(key + ".pub", "ssh-ed25519 " + new string('A', 68) + " kompyuter-ryadom\n");
        return 0;
    }

    // Номер вызова: счётчик в папке «сервера».
    static int Next()
    {
        string f = Path.Combine(server, "calls.txt");
        int n = 0;
        try { n = int.Parse(File.ReadAllText(f).Trim()); } catch { }
        n++;
        File.WriteAllText(f, n.ToString());
        return n;
    }

    // C:\a\b → /c/a/b (для bash из Git для Windows).
    static string Posix(string p)
    {
        p = Path.GetFullPath(p).Replace('\\', '/');
        return p.Length >= 2 && p[1] == ':' ? "/" + char.ToLowerInvariant(p[0]) + p.Substring(2) : p;
    }

    static int Run(string[] a)
    {
        if (scenario == "pausekeygen") return 255; // Лишний SSH уже учтён в calls.txt.
        List<string> rest = new List<string>();
        for (int i = 0; i < a.Length; i++)
        {
            string s = a[i];
            if (s.Length >= 2 && s[0] == '-' && rest.Count == 0 && host.Length == 0)
            {
                char c = s[1];
                if ("FiopleJbcmEDLRWBSw".IndexOf(c) < 0) { Log("флаг " + s); continue; }
                string val = s.Length > 2 ? s.Substring(2) : (i + 1 < a.Length ? a[++i] : "");
                if (c == 'o')
                {
                    int e = val.IndexOf('=');
                    if (e < 0) e = val.IndexOf(' ');
                    string k = e > 0 ? val.Substring(0, e).Trim() : val, v = e > 0 ? val.Substring(e + 1).Trim() : "";
                    if (v.Length >= 2 && v[0] == '"' && v[v.Length - 1] == '"') v = v.Substring(1, v.Length - 2);
                    opt[k] = v;
                }
                else if (c == 'i') keyFile = val;
                else if (c == 'l') user = val;
                else if (c == 'F') opt["-F"] = val;
                else if (c == 'p') opt["Port"] = val;
                continue;
            }
            if (host.Length == 0)
            {
                int at = s.LastIndexOf('@');
                if (at > 0) { user = s.Substring(0, at); host = s.Substring(at + 1); } else host = s;
                continue;
            }
            rest.Add(s);
        }
        string remote = string.Join(" ", rest.ToArray());
        Log("куда: " + user + "@" + host + ", команда: «" + remote + "»");
        foreach (KeyValuePair<string, string> kv in opt) Log("опция " + kv.Key + "=" + kv.Value);

        // ---- сеть ----
        if (scenario == "noresolve") { Err("ssh: Could not resolve hostname " + host + ": No such host is known. "); return 255; }
        if (scenario == "timeout") { Err("ssh: connect to host " + host + " port 22: Connection timed out"); return 255; }
        if (scenario == "refused") { Err("ssh: connect to host " + host + " port 22: Connection refused"); return 255; }
        if (scenario == "reset") { Err("kex_exchange_identification: read: Connection reset"); Err("Connection reset by " + host + " port 22"); return 255; }

        // ---- ключ сервера: known_hosts дописывает ssh (StrictHostKeyChecking=accept-new) ----
        string kh;
        if (!opt.TryGetValue("UserKnownHostsFile", out kh) || kh.Length == 0) { Err("подстава: нет UserKnownHostsFile"); return 250; }
        if (scenario == "hostkey")
        {
            Err("@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@");
            Err("@    WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED!     @");
            Err("@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@");
            Err("IT IS POSSIBLE THAT SOMEONE IS DOING SOMETHING NASTY!");
            Err("Host key for " + host + " has changed and you have requested strict checking.");
            Err("Host key verification failed.");
            return 255;
        }
        string known = File.Exists(kh) ? File.ReadAllText(kh) : "";
        // Ключ «сервера» — настоящий ed25519 (выброшенный ключ пробы): по нему ssh-keygen -l считает отпечаток.
        string mine = host + " ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIGOdOvQjTY9LTpbtp3Nsj1hhD6Y4FphSqjJI2lAgKtfl";
        bool had = false;
        foreach (string l in known.Split('\n')) if (l.Trim() == mine) had = true;
        string shk;
        opt.TryGetValue("StrictHostKeyChecking", out shk);
        if (!had)
        {
            if (shk != "accept-new") { Err("No ED25519 host key is known for " + host + " and you have requested strict checking."); Err("Host key verification failed."); return 255; }
            File.AppendAllText(kh, mine + "\n");
            Log("known_hosts: добавлен " + host);
        }

        // ---- вход ----
        HashSet<string> auth = new HashSet<string>();
        if (File.Exists(AuthKeys)) foreach (string l in File.ReadAllLines(AuthKeys)) { string t = Two(l); if (t.Length > 0) auth.Add(t); }
        bool pwOff = File.Exists(Path.Combine(server, "password-off"));
        if (scenario == "wrongpass") pwOff = false;
        if (scenario == "nopassword") pwOff = true;
        bool ok = false;
        string how = "";
        // denied — ключ при заказе не вставили; wrongpass и nopassword — тоже свежий сервер без ключа.
        bool keyless = scenario == "denied" || scenario == "wrongpass" || scenario == "nopassword";
        if (!keyless && keyFile.Length > 0 && Opt("PubkeyAuthentication", "yes") != "no")
        {
            if (!File.Exists(keyFile)) Log("ключа " + keyFile + " нет");
            else if (!Strict(keyFile)) { Err("Load key \"" + keyFile + "\": bad permissions"); Log("ключ отвергнут: права шире, чем у владельца"); }
            else if (File.Exists(keyFile + ".pub") && auth.Contains(Two(File.ReadAllText(keyFile + ".pub")))) { ok = true; how = "ключ"; }
        }
        if (!ok && !pwOff && scenario != "denied" && Opt("PasswordAuthentication", "yes") != "no" && Opt("BatchMode", "no") != "yes")
        {
            string ap = Environment.GetEnvironmentVariable("SSH_ASKPASS") ?? "";
            string req = Environment.GetEnvironmentVariable("SSH_ASKPASS_REQUIRE") ?? "";
            int prompts = 3;
            int.TryParse(Opt("NumberOfPasswordPrompts", "3"), out prompts);
            if (ap.Length == 0 || req != "force") Log("пароль спросить нечем: нет SSH_ASKPASS или SSH_ASKPASS_REQUIRE не force");
            else
                for (int k = 0; k < prompts && !ok; k++)
                {
                    string got = Askpass(ap, user + "@" + host + "'s password: ");
                    bool right = got != null && Sha(got) == Get("pass_sha256").ToLowerInvariant();
                    Log("askpass: ответ " + (got == null ? "не получен" : (right ? "верный" : "неверный") + ", длина " + got.Length));
                    if (right) { ok = true; how = "пароль"; }
                    else if (got != null) Err("Permission denied, please try again.");
                }
        }
        if (!ok)
        {
            Err(user + "@" + host + ": Permission denied (" + (pwOff ? "publickey" : "publickey,password") + ").");
            return 255;
        }
        Log("вошёл: " + how);

        // ---- команда ----
        byte[] inb;
        using (MemoryStream ms = new MemoryStream()) { Console.OpenStandardInput().CopyTo(ms); inb = ms.ToArray(); }
        string stdin = Encoding.UTF8.GetString(inb);
        if (inb.Length > 0) File.WriteAllBytes(Path.Combine(server, "stdin-" + call + ".txt"), inb);
        Log("stdin: " + inb.Length + " байт");
        if (remote == "echo RYADOM_HELLO") { Out("RYADOM_HELLO"); return 0; }
        if (remote == "true") return 0;
        if (remote != "bash -s" && remote != "sudo -n bash -s") { Log("неизвестная команда"); return 127; }
        if (stdin.StartsWith("owner="))
        {
            if (shk != "yes" || stdin.Contains("authorized_keys") || stdin.Contains("setup.sh")) return 79;
            bool probe = stdin.Contains("\nrequested=check\n");
            bool packages = stdin.Contains("\nrequested=packages\n");
            bool stopped = scenario == "stopped";
            bool installed = scenario == "recover" || stopped;
            string marker = Path.Combine(server, "packages-" + scenario);
            Log(probe ? "wizard check" : packages ? "wizard packages" : "wizard install");
            if (packages)
            {
                if (stdin.Contains("RYADOM_FILE") || stdin.Contains("systemctl enable") || stdin.Contains("ufw allow")) return 83;
                if (!stdin.Contains("\napproved_packages=apt:python3,iproute2\n") || !stdin.Contains("apt-get -")) return 84;
                if (scenario == "pkgfail") { Err("RYADOM_ERR repository"); return 3; }
                File.WriteAllText(marker, "ok");
                Out("RYADOM_INSTALLED=ok");
                return 0;
            }
            if (probe)
            {
                if (stdin.Contains("RYADOM_FILE") || stdin.Contains("systemctl enable") || stdin.Contains("ufw allow") || stdin.Contains("apt-get -")) return 80;
                if (scenario == "busy") { Err("RYADOM_ERR busy"); return 3; }
                if (scenario == "badpkgs") { Out("RYADOM_PACKAGES=apt:python3;false"); return 0; }
                if (scenario.StartsWith("pkg") && (!File.Exists(marker) || scenario == "pkgagain"))
                { Out("RYADOM_PACKAGES=apt:python3,iproute2"); return 0; }
                Out("RYADOM_PORT=" + (scenario == "badport" ? "7443;false" : "9443"));
                Out("RYADOM_FIREWALL=" + (installed ? "keep" : "ufw"));
                Out("RYADOM_PRESENT=" + (stopped ? "stopped" : installed ? "yes" : "no"));
                return 0;
            }
            if (scenario == "changed") { Err("RYADOM_ERR changed"); return 3; }
            if (!stdin.Contains("\nrequested=9443\n") || (stdin.Contains("RYADOM_FILE") == installed)) return 81;
            if (stopped && !stdin.Contains("\napproved_present=stopped\n")) return 82;
            Err("RYADOM_STEP service");
            Err("RYADOM_STEP network");
            Out("RELAY_PIN=" + Get("pin"));
            Out("RELAY_SECRET=" + Get("secret"));
            return 0;
        }
        if (stdin.IndexOf("RYADOM_KEY_INSTALL", StringComparison.Ordinal) >= 0)
        {
            Log("сценарий ключа: исполняю bash, HOME = <server>\\home");
            return Bash(stdin, "");
        }
        if (stdin.IndexOf("ryadom_put", StringComparison.Ordinal) >= 0)
        {
            if (scenario == "pausesetup")
            {
                // Стенд закроет доступ именно во время SSH, пока мастер ждёт ответа.
                File.WriteAllText(Path.Combine(server, "ssh-wait"), "1");
                string go = Path.Combine(server, "ssh-go");
                for (int i = 0; i < 300 && !File.Exists(go); i++) System.Threading.Thread.Sleep(100);
                if (!File.Exists(go)) return 126;
            }
            string box = Path.Combine(server, "root-ryadom-setup");
            Directory.CreateDirectory(box);
            const string dline = "D=/root/ryadom-setup\n";
            int n = Regex.Matches(stdin, Regex.Escape(dline)).Count;
            if (n != 1) { Log("в сценарии настройки нет строки " + dline.Trim() + " (или она не одна: " + n + ")"); return 126; }
            stdin = stdin.Replace(dline, "D='" + Posix(box) + "'\n");
            if (scenario == "badcopy")
            {
                // Испортить один знак relay.py по дороге: сверку SHA-256 делает сам сценарий.
                Match m = Regex.Match(stdin, "ryadom_put relay\\.py <<'RYADOM_EOF'\n([A-Za-z0-9+/])");
                int at = m.Groups[1].Index;
                stdin = stdin.Substring(0, at) + (stdin[at] == 'A' ? 'B' : 'A') + stdin.Substring(at + 1);
            }
            Log("сценарий настройки: исполняю bash в песочнице (D → <server>\\root-ryadom-setup)");
            return Bash(Prelude() + stdin, "");
        }
        Log("неизвестный сценарий в stdin");
        return 127;
    }

    // Заглушки сервера и перехват setup.sh: вызов «bash $D/setup.sh …» уходит в эту же подставу.
    static string Prelude()
    {
        string stubs = Path.Combine(server, "stubs");
        if (Directory.Exists(stubs)) Directory.Delete(stubs, true);
        Directory.CreateDirectory(stubs);
        Stub(stubs, "id", "if [ \"${1:-}\" = -u ]; then echo " + (scenario == "notroot" ? "1000" : "0") + "; else echo 'uid=0(root) gid=0(root)'; fi");
        Stub(stubs, "systemctl", "exit 0");
        if (scenario != "noos") Stub(stubs, "apt-get", "exit 0");
        if (scenario != "nopython") Stub(stubs, "python3", "echo 3.12");
        else Stub(stubs, "python3", "exit 127");
        Stub(stubs, "df", "printf 'Filesystem 1024-blocks Used Available Capacity Mounted on\\n/dev/vda1 10000000 2000000 %s 20%% /\\n' " +
             (scenario == "nospace" ? "51200" : "8123456"));
        return "export PATH='" + Posix(stubs) + "':\"$PATH\"\n" +
               "bash() { if [ \"${1:-}\" = \"$D/setup.sh\" ]; then '" + Posix(me) + "' --setup-emul \"$@\"; else command bash \"$@\"; fi; }\n";
    }

    static void Stub(string dir, string name, string body)
    {
        File.WriteAllText(Path.Combine(dir, name), "#!/bin/sh\n" + body + "\n", new UTF8Encoding(false));
    }

    // Сценарий — на вход настоящему bash; его вывод — дальше, как вывод с сервера.
    static int Bash(string script, string unused)
    {
        string home = Path.Combine(server, "home");
        Directory.CreateDirectory(home);
        ProcessStartInfo psi = new ProcessStartInfo(Get("bash"), "-s");
        psi.UseShellExecute = false; psi.CreateNoWindow = true;
        psi.RedirectStandardInput = true; psi.RedirectStandardOutput = true; psi.RedirectStandardError = true;
        psi.StandardOutputEncoding = new UTF8Encoding(false); psi.StandardErrorEncoding = new UTF8Encoding(false);
        psi.EnvironmentVariables["HOME"] = home;
        psi.WorkingDirectory = home;
        using (Process p = Process.Start(psi))
        {
            p.OutputDataReceived += delegate(object s, DataReceivedEventArgs e) { if (e.Data != null) Out(e.Data); };
            p.ErrorDataReceived += delegate(object s, DataReceivedEventArgs e) { if (e.Data != null) Err(e.Data); };
            p.BeginOutputReadLine();
            p.BeginErrorReadLine();
            byte[] b = Encoding.UTF8.GetBytes(script);
            p.StandardInput.BaseStream.Write(b, 0, b.Length);
            p.StandardInput.Close();
            p.WaitForExit();
            p.WaitForExit(2000);   // дочитать вывод
            Log("bash: код " + p.ExitCode);
            return p.ExitCode;
        }
    }

    // ---- setup.sh «как на сервере»: его вызов перехвачен функцией bash ----
    static int SetupEmul(string[] a)
    {
        StringBuilder sl = new StringBuilder();
        string args = string.Join(" ", a, 1, a.Length - 1);
        string apt = Environment.GetEnvironmentVariable("APT_CONFIG") ?? "";
        string aptText = apt.Length > 0 && File.Exists(Win(apt)) ? File.ReadAllText(Win(apt)) : "";
        sl.Append("setup.sh вызван: ").Append(args).Append("\r\n");
        sl.Append("APT_CONFIG: ").Append(apt.Length > 0 ? apt : "(нет)").Append(" — ")
          .Append(aptText.IndexOf("DPkg::Lock::Timeout", StringComparison.Ordinal) >= 0 ? "с DPkg::Lock::Timeout" : "БЕЗ ожидания apt").Append("\r\n");
        int stdinByte = -1;
        try { stdinByte = Console.OpenStandardInput().ReadByte(); } catch { }
        sl.Append("stdin setup.sh: ").Append(stdinByte < 0 ? "пустой" : "НЕ ПУСТОЙ (съел бы сценарий)").Append("\r\n");
        File.AppendAllText(Path.Combine(server, "setup-emul.txt"), sl.ToString(), new UTF8Encoding(false));
        File.AppendAllText(Path.Combine(server, "setup-runs.txt"), "1\n");
        if (scenario == "nopython")
        {
            Err("[ryadom] ставлю пакеты: python3");
            Err("E: Unable to locate package python3");
            return 100;
        }
        if (scenario == "aptlock")
        {
            Err("[ryadom] ставлю пакеты: unattended-upgrades");
            Err("E: Could not get lock /var/lib/dpkg/lock-frontend. It is held by process 1234 (unattended-upgr)");
            return 100;
        }
        string made = Path.Combine(server, "relay-made");
        if (!File.Exists(made))
        {
            Err("[ryadom] создан пользователь ryadom-relay (без входа, без домашней папки)");
            Err("[ryadom] создаю ключ и сертификат сервера");
            File.WriteAllText(made, "1");
        }
        Err("[relay] конфиг в порядке: порт ПК 8443, порт устройств 443");
        if (scenario == "servicefail")
        {
            Err("Nov 24 10:00:00 vps python3[999]: Traceback (most recent call last):");
            Err("[ryadom] ОШИБКА: служба ryadom-relay не запустилась (журнал выше)");
            return 1;
        }
        Err("[ryadom] служба ryadom-relay работает");
        Err("[ryadom] файрвол: ufw");
        if (File.Exists(AuthKeys) && new FileInfo(AuthKeys).Length > 0)
        {
            Err("[ryadom] SSH: вход только по ключу");
            File.WriteAllText(Path.Combine(server, "password-off"), "1");
        }
        else Err("[ryadom] ВНИМАНИЕ: ключей SSH (authorized_keys) нет — вход по паролю НЕ выключаю, чтобы не запереть сервер");
        Err("[ryadom] готово. Две строки ниже — в txt\\vps.txt на ПК (pin= и secret=), вместе с host= и port=8443");
        if (scenario != "noreply")
        {
            Out("RELAY_PIN=" + Get("pin"));
            Out("RELAY_SECRET=" + Get("secret"));
        }
        return 0;
    }

    // /c/a/b → C:\a\b
    static string Win(string p)
    {
        return p.Length >= 3 && p[0] == '/' && p[2] == '/' ? char.ToUpperInvariant(p[1]) + ":" + p.Substring(2).Replace('/', '\\') : p;
    }

    static string Opt(string k, string def) { string v; return opt.TryGetValue(k, out v) ? v : def; }

    // «ssh-ed25519 AAAA…» — первые два поля строки ключа.
    static string Two(string l)
    {
        string[] p = l.Trim().Split(new char[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
        return p.Length >= 2 && p[0].StartsWith("ssh-", StringComparison.Ordinal) ? p[0] + " " + p[1] : "";
    }

    static string Sha(string s)
    {
        using (SHA256 h = SHA256.Create())
        {
            byte[] d = h.ComputeHash(Encoding.UTF8.GetBytes(s));
            StringBuilder b = new StringBuilder();
            foreach (byte x in d) b.Append(x.ToString("x2"));
            return b.ToString();
        }
    }

    // Как в Win32-OpenSSH (check_secure_file_permission): владелец — я, SYSTEM или
    // Администраторы; доступ есть только у них.
    static bool Strict(string f)
    {
        FileSecurity fs = File.GetAccessControl(f);
        SecurityIdentifier mine = WindowsIdentity.GetCurrent().User;
        SecurityIdentifier sys = new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null);
        SecurityIdentifier adm = new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null);
        SecurityIdentifier own = (SecurityIdentifier)fs.GetOwner(typeof(SecurityIdentifier));
        if (!own.Equals(mine) && !own.Equals(sys) && !own.Equals(adm)) return false;
        foreach (FileSystemAccessRule r in fs.GetAccessRules(true, true, typeof(SecurityIdentifier)))
        {
            if (r.AccessControlType != AccessControlType.Allow) continue;
            SecurityIdentifier s = (SecurityIdentifier)r.IdentityReference;
            if (s.Equals(mine) || s.Equals(sys) || s.Equals(adm) || s.Equals(own)) continue;
            Log("права: лишний доступ у " + s.Value);
            return false;
        }
        return true;
    }

    // Как настоящий ssh: запустить SSH_ASKPASS с текстом вопроса одним аргументом и
    // прочитать ответ из его stdout.
    static string Askpass(string exe, string prompt)
    {
        ProcessStartInfo psi = new ProcessStartInfo(exe, "\"" + prompt + "\"");
        psi.UseShellExecute = false; psi.CreateNoWindow = true;
        psi.RedirectStandardOutput = true; psi.RedirectStandardInput = true;
        psi.StandardOutputEncoding = Encoding.UTF8;
        Log("askpass: запуск «" + exe + "» «" + prompt + "»");
        try
        {
            using (Process p = Process.Start(psi))
            {
                p.StandardInput.Close();
                string o = p.StandardOutput.ReadToEnd();
                if (!p.WaitForExit(20000)) { try { p.Kill(); } catch { } return null; }
                Log("askpass: код выхода " + p.ExitCode);
                if (p.ExitCode != 0) return null;
                return o.TrimEnd('\r', '\n');
            }
        }
        catch (Exception ex) { Log("askpass: не запустился: " + ex.Message); return null; }
    }
}
