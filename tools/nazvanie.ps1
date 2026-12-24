# Проверка названия: в видимом человеку нет старого имени программы ПК «Телефон на экране»
# (с 24.11.2026 вся связка называется «Компьютер рядом»). Падает (код 1), пока оно есть.
#   powershell -ExecutionPolicy Bypass -File tools\nazvanie.ps1 -Exe <собранный exe> [-Repo <папка исходников>]
# Что смотрит:
#   1. все строки exe (куча #US — каждая строковая константа программы);
#   2. описание файла exe (его показывают брандмауэр, диспетчер задач, «Свойства»);
#   3. окна: заголовок и все тексты и подсказки, собранные через отражение, без показа;
#   4. значок у часов: подсказка и пункты меню (значок создаётся спрятанным);
#   5. тексты бота (Адреса, Состояние, кнопки) и страницу (сама страница, вход по коду);
#   6. исходники клиентов и документы: ноутбук, Android, README, docs, vps, tools.
# Старое имя, оставленное нарочно (служба, автозапуск, мьютексы, пути, exe), — список $Можно
# с причиной. Его сменят вместе с установщиком и переездом настроек.
# Программа не запускается: exe грузится в этот процесс, сервер и бот не поднимаются,
# файлы пишутся только во временную папку.
param([Parameter(Mandatory = $true)][string]$Exe, [string]$Repo = '')
$ErrorActionPreference = 'Stop'
$Sam = $MyInvocation.MyCommand.Path
if (-not $Repo) { $Repo = Split-Path -Parent (Split-Path -Parent $Sam) }
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$Exe = (Resolve-Path -LiteralPath $Exe).Path

$Sp = '(?:\s| |\\u00[Aa]0|&nbsp;)+'
$Staroe = [regex]('[Тт]елефон[а-я]*' + $Sp + 'на' + $Sp + 'экран')
$Lat = [regex]'(?i)telefon(?:%20|[\s_-])*na(?:%20|[\s_-])*ekran'
$Novoe = 'Компьютер рядом'

# Старое имя, которое остаётся нарочно. [0] — образец, [1] — почему, [2] — где можно
# (по началу подписи места): строки exe, исходники — или везде.
$Exe_ = '^строка exe$'; $Isx = '^.+:\d+$'
$Можно = @(
    @('^Local\\TelefonNaEkrane\.Main\.Show$', 'событие показа уже открытого окна', $Exe_),
    @('^Global\\TelefonNaEkrane\.Waiting\.$', 'префикс события ожидания', $Exe_),
    @('^SYSTEM\\CurrentControlSet\\Services\\TelefonNaEkrane$', 'путь раздела Windows для сверки режима при обновлении', $Exe_),
    @('^Телефон на экране\.exe(?:\.man|\.sig)?$', 'имя файла и его подписей в комплекте обновления', $Exe_),
    @('^\\Programs\\Компьютер рядом\\Телефон на экране\.exe$', 'путь программы для текущего пользователя', $Exe_),
    @("Get-Process -Name 'Телефон на экране','swap' -ErrorAction SilentlyContinue", 'имена процессов при проверке обновления', '^tools\\stend\\recovery\\update-loopback\.ps1:\d+$'),
    @('^Телефон на экране$', 'имя значения автозапуска HKCU\…\Run (Core.RunName и Svc): его ищет Коробка (run_klyuch), смена — вместе с переездом', $Exe_),
    @('^Телефон на экране — доступ до входа$', 'Svc.Display — отображаемое имя службы, не менять до установщика', $Exe_),
    @('^description TelefonNaEkrane "Запускает «Телефон на экране» до входа в Windows', 'Svc — описание службы (sc description), ставится при установке службы', $Exe_),
    @('^TelefonNaEkrane$', 'Svc.Name — имя службы и папка ProgramData\TelefonNaEkrane', $Exe_),
    @('^Global\\TelefonNaEkrane\.(Agent|Show|SAS)$', 'Svc — мьютекс и события службы', $Exe_),
    @('^Local\\TelefonNaEkrane\.(Yield\.|Vstroeno|Vstroeno\.Show)$', 'Vstraivanie.cs — события встроенной копии', $Exe_),
    @('^[a-z]+ TelefonNaEkrane( |$)', 'Svc — команды sc для службы TelefonNaEkrane', $Exe_),
    @('^otpauth://totp/Telefon%20na%20ekrane:$|^&issuer=Telefon%20na%20ekrane$', 'имя в аутентификаторе (issuer): у уже добавленной записи оно останется старым', $Exe_),
    @('«Telefon na ekrane»', 'подсказка «шесть цифр у …» — совпадает с именем записи в аутентификаторе', '.'),
    @('^telefon-na-ekrane-noutbuk\.zip$', 'архив для второго компьютера под прежним именем — запасной, если новый не положен', $Exe_),
    # исходники и документы: пути, имя exe и процесса, имя репозитория
    @('Телефон на экране\.exe|-Name "Телефон на экране"', 'имя exe и процесса не меняется', $Isx),
    @('(Desktop|рабочем столе|USERPROFILE)[^«»]*Телефон на экране|Телефон на экране\\(txt|program|update)|папк[а-я]* "Телефон на экране"', 'папка программы у владельца', $Isx),
    @('пути с русскими буквами', 'про путь к исходникам', $Isx),
    @('[Рр]аньше[^«]{0,40}«Телефон на экране»', 'упоминание прежнего названия', $Isx),
    @('TelefonNaEkrane', 'внутреннее имя службы, мьютексов, ProgramData', $Isx),
    @('репозиторий telefon-na-ekrane|github\.com/[^/\s]+/telefon-na-ekrane', 'имя репозитория', $Isx)
)

$Plohie = New-Object System.Collections.Generic.List[string]
$Ostavleno = New-Object System.Collections.Generic.List[string]
function Sverit([string]$Gde, [string]$Tekst) {
    if (-not $Tekst) { return }
    if (-not ($Staroe.IsMatch($Tekst) -or $Lat.IsMatch($Tekst))) { return }
    foreach ($m in $Можно) {
        if ($Gde -match $m[2] -and $Tekst -match $m[0]) { $Ostavleno.Add("$Gde — $($m[1])"); return }
    }
    $k = $Tekst -replace '\s+', ' '
    if ($k.Length -gt 180) {
        $i = [Math]::Max(0, [Math]::Min($Staroe.Match($k).Index, $Lat.Match($k).Index) - 60)
        if (-not $Staroe.IsMatch($k)) { $i = [Math]::Max(0, $Lat.Match($k).Index - 60) }
        elseif (-not $Lat.IsMatch($k)) { $i = [Math]::Max(0, $Staroe.Match($k).Index - 60) }
        $k = '…' + $k.Substring($i, [Math]::Min(180, $k.Length - $i)) + '…'
    }
    $Plohie.Add("$Gde`: $k")
}

# ---------- 1. строки exe ----------
Add-Type -TypeDefinition @'
using System; using System.Collections.Generic; using System.Text;
public static class UsHeap {
    public static string[] Read(byte[] b) {
        int root = -1;
        for (int i = 0; i + 4 <= b.Length; i++)
            if (b[i] == 0x42 && b[i+1] == 0x53 && b[i+2] == 0x4A && b[i+3] == 0x42) { root = i; break; }
        if (root < 0) throw new Exception("no metadata");
        int vlen = BitConverter.ToInt32(b, root + 12);
        int p = root + 16 + vlen;
        int n = BitConverter.ToUInt16(b, p + 2); p += 4;
        int off = -1, size = 0;
        for (int s = 0; s < n; s++) {
            int o = BitConverter.ToInt32(b, p), z = BitConverter.ToInt32(b, p + 4); p += 8;
            int e = p; while (b[e] != 0) e++;
            string name = Encoding.ASCII.GetString(b, p, e - p);
            p = (e + 4) & ~3;
            if (name == "#US") { off = root + o; size = z; }
        }
        if (off < 0) throw new Exception("no #US");
        List<string> r = new List<string>();
        int q = off + 1, end = off + size;
        while (q < end) {
            int c = b[q], len;
            if ((c & 0x80) == 0) { len = c; q += 1; }
            else if ((c & 0xC0) == 0x80) { len = ((c & 0x3F) << 8) | b[q+1]; q += 2; }
            else { len = ((c & 0x1F) << 24) | (b[q+1] << 16) | (b[q+2] << 8) | b[q+3]; q += 4; }
            if (len == 0) continue;
            r.Add(Encoding.Unicode.GetString(b, q, len - 1));
            q += len;
        }
        return r.ToArray();
    }
}
'@
$us = [UsHeap]::Read([IO.File]::ReadAllBytes($Exe))
foreach ($s in $us) { Sverit 'строка exe' $s }
"строк в exe: $($us.Count)"

# ---------- 2. описание exe ----------
$vi = [Diagnostics.FileVersionInfo]::GetVersionInfo($Exe)
foreach ($p in 'FileDescription', 'ProductName') {
    $v = $vi.$p
    if ($v -ne $Novoe) { $Plohie.Add("описание exe: $p = «$v», нужно «$Novoe»") }
    else { "описание exe: $p = «$v»" }
}

# ---------- 3–5. окна, значок, бот, страница — через отражение ----------
Add-Type -AssemblyName PresentationFramework, System.Windows.Forms
$tmp = Join-Path $env:TEMP ('ryadom-nazvanie-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force (Join-Path $tmp 'txt') | Out-Null
try {
    $asm = [Reflection.Assembly]::LoadFrom($Exe)
    $BF = [Reflection.BindingFlags]'Static,Public,NonPublic'
    function Goloe($v) { if ($v -is [Management.Automation.PSObject]) { $v.PSObject.BaseObject } else { $v } }
    function Pole([string]$t, [string]$f, $v) { $asm.GetType($t).GetField($f, $BF).SetValue($null, (Goloe $v)) }
    function Zvat([string]$t, [string]$m, [object[]]$a = @()) {
        $g = New-Object 'object[]' $a.Count
        for ($i = 0; $i -lt $a.Count; $i++) { $g[$i] = Goloe $a[$i] }
        $asm.GetType($t).GetMethod($m, $BF).Invoke($null, $g)
    }
    $txt = [string](Join-Path $tmp 'txt'); $prog = [string](Join-Path $tmp 'program')
    Pole 'Core' 'Shot' $true; Pole 'Core' 'Test' $true
    Pole 'Core' 'Root' $tmp; Pole 'Core' 'TxtDir' $txt; Pole 'Core' 'ProgDir' $prog
    Pole 'Core' 'CfgFile' (Join-Path $txt 'config.txt'); Pole 'Core' 'StFile' (Join-Path $txt 'state.txt')
    Pole 'Core' 'WfFile' (Join-Path $txt 'wifi.txt')
    Pole 'Core' 'Adb' (Join-Path $prog 'adb.exe'); Pole 'Core' 'Scr' (Join-Path $prog 'scrcpy.exe')
    $S = $asm.GetType('Core').GetField('S', $BF).GetValue($null)
    foreach ($kv in @{ SND = 'ON'; SNDQ = 'NORM'; MICBOTH = 'OFF'; PADLOCAL = 'ON'; PADSPEED = '5'; PADSCROLL = '5'; PADFINE = '30'; PADDZ = '25'; VDD = 'OFF'; CODECV = '2' }.GetEnumerator()) { $S[$kv.Key] = $kv.Value }
    Zvat 'Core' 'Defaults'
    Zvat 'T' 'Init'
    Zvat 'PhoneCast.Srv' 'MakePin' @($txt)

    # окна
    $app = New-Object System.Windows.Application
    $app.ShutdownMode = 'OnExplicitShutdown'
    function Teksty($o, $acc, [int]$d) {
        if ($null -eq $o -or $d -gt 60) { return }
        if ($o -is [string]) { $acc.Add($o); return }
        if ($o -is [System.Windows.Controls.TextBlock]) { $acc.Add($o.Text) }
        if ($o -is [System.Windows.Controls.TextBox]) { $acc.Add($o.Text) }
        if ($o -is [System.Windows.Documents.Run]) { $acc.Add($o.Text) }
        if ($o -is [System.Windows.FrameworkElement] -and $o.ToolTip -is [string]) { $acc.Add($o.ToolTip) }
        if ($o -is [System.Windows.Controls.HeaderedContentControl] -and $o.Header -is [string]) { $acc.Add($o.Header) }
        if ($o -is [System.Windows.DependencyObject]) {
            foreach ($c in [System.Windows.LogicalTreeHelper]::GetChildren($o)) { Teksty $c $acc ($d + 1) }
        }
    }
    foreach ($w in 'MainWindow', 'CastWindow', 'BotWindow', 'SettingsWindow', 'CastSettingsWindow', 'GateWindow', 'LogWindow') {
        $acc = New-Object System.Collections.Generic.List[string]
        try {
            $win = [Activator]::CreateInstance($asm.GetType($w), $true)
            $acc.Add($win.Title)
            Teksty $win.Content $acc 0
            "окно $w`: «$($win.Title)», текстов $($acc.Count)"
            foreach ($t in $acc) {
                Sverit "окно $w" $t
                if ($w -in 'MainWindow','BotWindow','CastSettingsWindow' -and
                    ($t -creplace '«Служба безопасности»','') -match '\bслужб[а-яё]*\b') {
                    $Plohie.Add("окно $w — техническое название вместо режима доступа")
                }
            }
            try { $win.Close() } catch { }
        }
        catch { $Plohie.Add("окно $w не собралось: $($_.Exception.InnerException.Message)$($_.Exception.Message)") }
    }

    # значок у часов — спрятанный, меню и подсказка
    Pole 'Tray' 'SkrytNaStarte' $true
    Zvat 'Tray' 'Init' @($null, $null, $null)
    $ic = $asm.GetType('Tray').GetField('ic', $BF).GetValue($null)
    if ($ic -eq $null) { $Plohie.Add('значок у часов не создался') }
    else {
        "значок: «$($ic.Text)»"
        Sverit 'значок: подсказка' $ic.Text
        foreach ($it in $ic.ContextMenuStrip.Items) { Sverit 'значок: меню' $it.Text }
        Zvat 'Tray' 'Refresh'
        "значок после обновления: «$($ic.Text)»"
        Sverit 'значок: подсказка' $ic.Text
        Zvat 'Tray' 'Off'
    }

    # бот: без постоянного адреса и с ним, доступ закрыт и открыт (только флаг)
    foreach ($run in $false, $true) {
        foreach ($url in '', 'https://pc.example.netcraze.link/') {
            Pole 'PhoneCast.Home' 'Url' $url; Pole 'PhoneCast.Home' 'State' $(if ($url) { 'ok' } else { '' })
            Pole 'PhoneCast.Srv' 'Run' $run
            foreach ($m in 'Addresses', 'Status', 'NetSay', 'Keyboard') { Sverit "бот: $m" ([string](Zvat 'PhoneCast.Bot' $m)) }
        }
    }
    Pole 'PhoneCast.Srv' 'Run' $false
    "бот: Адреса, Состояние, старая кнопка, кнопки — проверены"

    # страница и вход по коду
    $html = [string]$asm.GetType('PhoneCast.Srv').GetField('Html', $BF).GetValue($null)
    Sverit 'страница' $html
    $ms = New-Object IO.MemoryStream
    Zvat 'PhoneCast.Srv' 'Login' @([IO.Stream]$ms, '')
    $login = [Text.Encoding]::UTF8.GetString($ms.ToArray())
    Sverit 'страница входа' $login
    "страница: $($html.Length) знаков, вход: $($login.Length) байт"
}
finally { Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue }

# ---------- 6. исходники клиентов и документы ----------
$fl = @()
foreach ($r in 'README.md', 'ЧТО ЭТО.txt', 'CLAUDE.md', 'СОБРАТЬ.bat') { $p = Join-Path $Repo $r; if (Test-Path -LiteralPath $p) { $fl += Get-Item -LiteralPath $p } }
foreach ($d in 'docs', 'ryadom-windows', 'ryadom-android\src', 'ryadom-android\res', 'vps', 'tools', '.claude') {
    $p = Join-Path $Repo $d
    if (Test-Path -LiteralPath $p) { $fl += Get-ChildItem -LiteralPath $p -Recurse -File -Include *.md, *.cs, *.java, *.xml, *.py, *.sh, *.service, *.ps1, *.bat, *.txt, *.js }
}
$fl += Get-ChildItem -LiteralPath (Join-Path $Repo 'ryadom-android') -File -Filter *.ps1 -ErrorAction SilentlyContinue
foreach ($f in $fl) {
    if ($f.FullName -eq $Sam) { continue }
    $rel = $f.FullName.Substring($Repo.Length).TrimStart('\')
    $n = 0
    foreach ($ln in [IO.File]::ReadAllLines($f.FullName, [Text.Encoding]::UTF8)) { $n++; Sverit "$rel`:$n" $ln }
}
"файлов исходников и документов: $($fl.Count)"

''
"Оставлено нарочно ($($Ostavleno.Count)):"
$Ostavleno | Sort-Object -Unique | ForEach-Object { "  $_" }
''
if ($Plohie.Count -gt 0) {
    "СТАРОЕ НАЗВАНИЕ В ВИДИМОМ ($($Plohie.Count)):"
    $Plohie | ForEach-Object { "  $_" }
    'ИТОГ: НЕТ'
    exit 1
}
'ИТОГ: ДА — старого названия в видимом нет'
exit 0
