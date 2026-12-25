# Отдельная сборка WPF, изолированный профиль, только петля и без захвата рабочего стола.
param([Parameter(Mandatory)][string]$OutDir)
$ErrorActionPreference = 'Stop'
if (Test-Path -LiteralPath $OutDir) { throw 'Нужна новая папка' }
if (Get-NetTCPConnection -State Listen -LocalPort 8796 -ErrorAction SilentlyContinue) { throw 'Порт стенда занят' }
$dir = (New-Item -ItemType Directory -Path $OutDir).FullName
$root = (Resolve-Path "$PSScriptRoot\..\..\..").ProviderPath
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs = 'System','System.Core','System.Drawing','System.Web.Extensions','System.Security','System.Xaml','WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework' | ForEach-Object {"/r:$fw\$_.dll"}
$csc = "$fw\csc.exe"
$stub = "$dir\testclient.exe"
& $csc /nologo /target:winexe /codepage:65001 @refs /unsafe /define:RYADOM_STEND,RYADOM_PROFILE_TEST "/out:$stub" "$root\ryadom-windows\ryadom.cs"
if ($LASTEXITCODE) { throw 'Сборка клиента' }

# Для проверки входа оставляем только TCP и поиск. Обычную программу не запускаем.
$src = [IO.File]::ReadAllText("$root\app.cs")
$i = $src.IndexOf('        lis = l;')
$j = $src.IndexOf('        Vps.Start();',$i)
if ($i -lt 0 -or $j -lt $i -or $j - $i -gt 600) { throw 'Изменился запуск тестового сервера' }
$j += '        Vps.Start();'.Length
$start = $src.Substring($i,$j-$i)
foreach ($call in 'Grab.Start();','Cable.Start();','Home.Kick();','Vps.Start();') {
    if (!$start.Contains($call)) {throw "Не найден $call"}
    $start = $start.Replace($call,'')
}
[IO.File]::WriteAllText("$dir\host.cs",$src.Substring(0,$i)+$start+$src.Substring($j))
& $csc /nologo /target:exe /codepage:65001 @refs /r:System.ServiceProcess.dll /r:System.IO.Compression.FileSystem.dll /r:System.Windows.Forms.dll /main:CheckPanel "/resource:$stub,release.ryadom-pc.exe" "/out:$dir\panel.exe" "$dir\host.cs" "$PSScriptRoot\ViewerCheck.cs"
if ($LASTEXITCODE) { throw 'Сборка стенда' }
try {
    & "$dir\panel.exe" | Tee-Object -FilePath "$dir\check.log"
    if ($LASTEXITCODE) { throw 'Встроенная панель не прошла проверку' }
} finally {
    # Только созданный этим запуском профиль. Сохраняем отчёт и рендеры для сравнения.
    foreach ($rel in 'txt\pin.txt','test-profile\settings.json','test-profile\settings.bak.json') {
        $p = Join-Path $dir $rel
        if ((Test-Path -LiteralPath $p -PathType Leaf) -and
            (Resolve-Path -LiteralPath $p).Path -eq $p -and
            !(Get-Item -LiteralPath (Split-Path -Parent $p)).LinkType -and !(Get-Item -LiteralPath $p).LinkType) {
            Remove-Item -LiteralPath $p
        }
    }
}
