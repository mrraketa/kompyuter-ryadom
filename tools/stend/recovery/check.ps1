# Запуск из PowerShell 7. Cценарии работают только на локальной петле.
param([string]$Python = 'python', [switch]$WithRelay, [switch]$WebOnly)
$ErrorActionPreference = 'Stop'
if ($WebOnly -and $WithRelay) { throw 'Выбери полную проверку с VPS или только прямой браузерный вход' }
$root = (Resolve-Path "$PSScriptRoot\..\..\..").Path
$fw = 'C:\Windows\Microsoft.NET\Framework64\v4.0.30319'
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:USERPROFILE\Downloads\android-sdk" }
$jdk = "$sdk\jdk\bin"
$s = Join-Path ([IO.Path]::GetTempPath()) ("ryadom-stend\recovery-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$s\program","$s\txt","$s\vps","$s\classes" | Out-Null
Write-Output "Стенд $s"
New-Item -ItemType Directory -Path "$s\ryadom-windows" | Out-Null
Copy-Item -LiteralPath "$root\ryadom-windows\ryadom.cs" -Destination "$s\ryadom-windows"
Copy-Item -LiteralPath "$root\app.ico","$root\СОБРАТЬ.bat" -Destination $s
Copy-Item -LiteralPath "$root\vps\relay.py","$root\vps\setup.sh","$root\vps\wizard.sh","$root\vps\ryadom-relay.service" -Destination "$s\vps"
# Пустые файлы убирают предложение загрузить части. Вместо ffmpeg — генератор
# коротких пакетов для проверки транспорта. Декодирование видео не проверяется.
New-Item -ItemType File -Path "$s\program\adb.exe","$s\program\scrcpy.exe" | Out-Null
$code = [IO.File]::ReadAllText("$root\app.cs")
$start = $code.IndexOf('        Svc.Desk();',$code.IndexOf('static bool CopyDesktop('))
if ($start -lt 0) { throw 'Не найден захват' }
$end = $code.IndexOf("`n    }", $start)
if ($end -le $start -or $end-$start -gt 2500) { throw 'Проверь границы захвата' }
$code = $code.Substring(0,$start) + '        gd.Clear(System.Drawing.Color.MediumSeaGreen); return !File.Exists("copy-failed.flag");' + $code.Substring($end)
# Оставляем настоящую проверку доступности и кэш 100 мс. Подменяем только ответ ОС.
$code = $code.Replace('if (Agent || Core.Test) return false;', 'if (Agent) return false;')
$a = $code.IndexOf('    static string InputDesk()')
$z = $code.IndexOf('    static void Watch()', $a)
if ($a -lt 0 -or $z -le $a -or $z-$a -gt 1400) {throw 'Не найден опрос рабочего стола'}
$code = $code.Substring(0,$a) + '    static string InputDesk() { return File.Exists("paused.flag") ? "" : File.Exists("other.flag") ? "Winlogon" : "Default"; }' + [Environment]::NewLine + $code.Substring($z)
if (!$code.Contains('File.Exists("paused.flag")') -or $code.Contains('return BitBlt(ddc,') -or $code.Contains('if (Agent || Core.Test) return false;')) {throw 'Стенд должен работать только с тестовым кадром'}
$code = $code.Replace('int sw = Inp.ScreenW, sh = Inp.ScreenH;','int sw = 320, sh = 180;')
[IO.File]::WriteAllText("$s\app.cs",$code)
# RYADOM_STEND ограничивает клиента петлёй и временными ключами.
Push-Location $s
try {
    & "$fw\csc.exe" /nologo /target:exe /out:program\ffmpeg.exe "$PSScriptRoot\Stub.cs"
    if ($LASTEXITCODE) { throw 'Не собрался источник' }
    cmd.exe /d /c 'СОБРАТЬ.bat < nul'
    if ($LASTEXITCODE -or !(Test-Path 'Телефон на экране.exe')) { throw 'Не собрался ПК' }
    foreach ($test in 'ServiceCheck', 'InstanceCheck') {
        & "$fw\csc.exe" /nologo /codepage:65001 /r:System.ServiceProcess.dll "/out:$test.exe" "$PSScriptRoot\$test.cs"
        if ($LASTEXITCODE) { throw "Не собрался $test" }
        & "$s\$test.exe" "$s\Телефон на экране.exe"
        if ($LASTEXITCODE) { throw "Ошибка $test" }
    }
    New-Item -ItemType File -Path 'synthetic.flag' | Out-Null
    & "$PSScriptRoot\web_site.ps1"
    if ($WebOnly) {
        & $Python -X utf8 "$PSScriptRoot\video.py" --web-only
        if ($LASTEXITCODE) { throw 'Ошибка проверки прямого браузерного входа' }
        & node "$PSScriptRoot\web.js"
        if ($LASTEXITCODE) { throw 'Ошибка проверки скрипта страницы' }
        return
    }
    & $Python -X utf8 "$PSScriptRoot\video.py"
    if ($LASTEXITCODE) { throw 'Ошибка восстановления изображения' }
    $files = Get-ChildItem "$root\ryadom-android\src\ru\raketo4ka\ryadom\net\*.java" | Select-Object -ExpandProperty FullName
    & "$jdk\javac.exe" -encoding UTF-8 -d classes $files "$PSScriptRoot\RouteCheck.java"
    if ($LASTEXITCODE) { throw 'Не собрался клиент Android' }
    & "$fw\csc.exe" /nologo /target:exe /unsafe /main:RouteCheck /out:RouteCheck.exe `
        "/r:$fw\WPF\PresentationFramework.dll" "/r:$fw\WPF\PresentationCore.dll" "/r:$fw\WPF\WindowsBase.dll" "/r:$fw\System.Xaml.dll" `
        /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /r:System.Security.dll `
        /define:RYADOM_STEND "$root\ryadom-windows\ryadom.cs" "$PSScriptRoot\RouteCheck.cs"
    if ($LASTEXITCODE) { throw 'Не собрался клиент ноутбука' }
    & $Python -X utf8 "$PSScriptRoot\routes.py" "$jdk\java.exe"
    if ($LASTEXITCODE) { throw 'Ошибка выбора адреса' }
    & node "$PSScriptRoot\web.js"
    if ($LASTEXITCODE) { throw 'Ошибка восстановления декодера страницы' }
    if ($WithRelay) {
        & "$jdk\javac.exe" -encoding UTF-8 -cp classes -d classes "$PSScriptRoot\RelayCheck.java"
        if ($LASTEXITCODE) { throw 'Не собрался тест Android через VPS' }
        $refs = @('System','System.Core','System.Drawing','System.Web.Extensions','System.Security',
            'System.Xaml','WPF\PresentationFramework','WPF\PresentationCore','WPF\WindowsBase') | ForEach-Object { "/r:$fw\$_.dll" }
        & "$fw\csc.exe" /nologo /target:exe /unsafe /main:RelayCheck /out:RelayCheck.exe @refs /define:RYADOM_STEND "$root\ryadom-windows\ryadom.cs" "$PSScriptRoot\RelayCheck.cs"
        if ($LASTEXITCODE) { throw 'Не собрался тест Windows через VPS' }
        & $Python -B -X utf8 -u "$PSScriptRoot\relay_clients.py" "$jdk\java.exe"
        if ($LASTEXITCODE) { throw 'Ошибка сквозного теста VPS' }
    }
} finally { Pop-Location }
