# Учебный вариант ПК собирается в новой папке. Обычная сборка этих путей не содержит.
[CmdletBinding()]
param([Parameter(Mandatory)][string] $Python, [Parameter(Mandatory)][string] $Destination)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..\..").ProviderPath
$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Destination)
if (Test-Path -LiteralPath $out) { throw 'Для сборки нужна новая папка' }
$null = New-Item -ItemType Directory -Path "$out\pc\vps","$out\images"
Copy-Item -LiteralPath "$root\app.ico","$root\СОБРАТЬ.bat" -Destination "$out\pc"
Copy-Item -LiteralPath "$root\vps\setup.sh","$root\vps\wizard.sh","$root\vps\relay.py","$root\vps\ryadom-relay.service" -Destination "$out\pc\vps"
# Для учебного сервера убираем захват так же, как в recovery/check.ps1.
$code = [IO.File]::ReadAllText("$root\app.cs")
$start = $code.IndexOf('                Svc.Desk();',$code.IndexOf('static class Grab'))
if ($start -lt 0) { throw 'Не найден захват' }
$end = $code.IndexOf('                if (Quality != lastQ)', $start)
if ($end -le $start -or $end-$start -gt 2500) { throw 'Проверь границы захвата' }
$code = $code.Substring(0,$start) + '                gd.Clear(System.Drawing.Color.MediumSeaGreen);' + [Environment]::NewLine + $code.Substring($end)
$code = $code.Replace('int sw = Inp.ScreenW, sh = Inp.ScreenH;','int sw = 320, sh = 180;')
# Прямой запуск помощника не должен поднимать обычную программу или службу.
$guard = 'if (PhoneCast.Master.IsAskpass(args)) { Environment.Exit(PhoneCast.Master.AskpassClient()); return; }'
if (!$code.Contains($guard)) {throw 'Проверь вход в программу'}
$code = $code.Replace($guard,$guard + [Environment]::NewLine + '        if (Array.IndexOf(args, "--port") < 0 || Array.IndexOf(args,"--no-input") < 0 || Array.IndexOf(args,"--ssh-dir") < 0) return;')
[IO.File]::WriteAllText("$out\pc\app.cs",$code)
Push-Location "$out\pc"
try {
    $log = cmd.exe /d /c 'СОБРАТЬ.bat < nul'
    if ($LASTEXITCODE) { $log | Select-Object -Last 10; throw 'Не собрался учебный сервер' }
} finally { Pop-Location }
$exe = (Resolve-Path "$out\pc\Телефон на экране.exe").ProviderPath
$paths = @{
    Driver = "$PSScriptRoot\praktika.py"
    Tests  = "$PSScriptRoot\proverka-praktiki.ps1"
    Shell  = "$PSHOME\pwsh.exe"
    Server = $exe
    Python = (Resolve-Path -LiteralPath $Python).ProviderPath
    Images = "$out\images"
    Report = "$out\self-check.log"
    Pids   = "$out\processes.log"
}
$src = foreach($key in $paths.Keys){
    if($key -notin 'Report','Pids' -and !(Test-Path -LiteralPath $paths[$key])) {throw "Нет файла для $key"}
    '    public const string '+$key+' = @"'+$paths[$key].Replace('"','""')+'";'
}
[IO.File]::WriteAllLines("$out\PracticePaths.cs",@('static class PracticePaths {')+$src+@('}'))
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs = 'System','System.Core','System.Drawing','System.Web.Extensions','System.Windows.Forms','System.ServiceProcess',
    'System.IO.Compression.FileSystem','System.Security','System.Xaml','WPF\PresentationFramework','WPF\PresentationCore',
    'WPF\WindowsBase' | ForEach-Object { "/r:$fw\$_.dll" }
$ui = "$out\Компьютер рядом — учебный режим.exe"
& "$fw\csc.exe" /nologo /target:winexe /codepage:65001 /main:MasterWindow /define:RYADOM_PRACTICE "/win32icon:$root\app.ico" "/out:$ui" @refs "$root\app.cs" "$PSScriptRoot\Praktika.cs" "$out\PracticePaths.cs"
if ($LASTEXITCODE -or !(Test-Path -LiteralPath $ui)) {throw 'Не удалось собрать окно практики'}
Write-Output $ui
