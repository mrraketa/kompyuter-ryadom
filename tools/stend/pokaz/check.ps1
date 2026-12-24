# Отдельная точка входа. Телефоны, сеть и рабочие настройки не используются.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..\..").Path
$fw = 'C:\Windows\Microsoft.NET\Framework64\v4.0.30319'
$dir = Join-Path ([IO.Path]::GetTempPath()) ("ryadom-stend\pokaz-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$dir\txt" | Out-Null
Push-Location $dir
try {
    $refs = @('System','System.Core','System.Drawing','System.Web.Extensions','System.Windows.Forms',
              'System.ServiceProcess','System.IO.Compression.FileSystem','System.Security','System.Xaml',
              'WPF\PresentationFramework','WPF\PresentationCore','WPF\WindowsBase') | ForEach-Object { "/r:$fw\$_.dll" }
    & "$fw\csc.exe" /nologo /target:exe /main:PokazCheck /out:PokazCheck.exe @refs "$root\app.cs" "$PSScriptRoot\PokazCheck.cs"
    if ($LASTEXITCODE) { throw 'Не собрался стенд показа телефона' }
    & "$dir\PokazCheck.exe"
    if ($LASTEXITCODE) { throw 'Ошибка проверки показа телефона' }
} finally { Pop-Location }
