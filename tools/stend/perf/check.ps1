# Проверки без установки, показа окон, ввода, устройств и сети.
param([string]$WorkDir = (Join-Path ([IO.Path]::GetTempPath()) ('ryadom-perf-' + [guid]::NewGuid().ToString('N'))))
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot\..\..\..").Path
$fw = "$env:windir\Microsoft.NET\Framework64\v4.0.30319"
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$HOME\Downloads\android-sdk" }
$jdk = "$sdk\jdk\bin"
New-Item -ItemType Directory -Path "$WorkDir\txt","$WorkDir\classes" | Out-Null
Push-Location -LiteralPath $WorkDir
try {
    $refs = @('System','System.Core','System.Drawing','System.Web.Extensions','System.Windows.Forms',
              'System.ServiceProcess','System.IO.Compression.FileSystem','System.Security','System.Xaml',
              'WPF\PresentationFramework','WPF\PresentationCore','WPF\WindowsBase') | ForEach-Object { "/r:$fw\$_.dll" }
    $shellSources = @()
    if (Test-Path "$root\Vstraivanie.cs") { $shellSources = @('/define:VSTRAIVANIE', "$root\Vstraivanie.cs", "$root\VstraivanieStaroe.cs") }
    & "$fw\csc.exe" /nologo /target:exe /main:PerfCheck /out:PerfCheck.exe @refs "$root\app.cs" @shellSources "$PSScriptRoot\PerfCheck.cs"
    if ($LASTEXITCODE) { throw 'Не собрался тест ПК' }
    & .\PerfCheck.exe
    if ($LASTEXITCODE) { throw 'Ошибка проверки ПК' }
    $net = Get-ChildItem -LiteralPath "$root\ryadom-android\src\ru\raketo4ka\ryadom\net" -Filter *.java | ForEach-Object FullName
    & "$jdk\javac.exe" -J-XX:ActiveProcessorCount=1 -J-XX:+UseSerialGC -J-XX:TieredStopAtLevel=1 --release 11 -encoding UTF-8 -d classes @net "$PSScriptRoot\VideoBufferCheck.java"
    if ($LASTEXITCODE) { throw 'Не собрался тест Android' }
    & "$jdk\java.exe" -XX:ActiveProcessorCount=1 -XX:+UseSerialGC -cp classes ru.raketo4ka.ryadom.net.VideoBufferCheck
    if ($LASTEXITCODE) { throw 'Ошибка проверки Android' }
} finally {
    Pop-Location
}
