# Проверяет только окно отдельного тестового процесса без ввода и сетевого доступа.
param([Parameter(Mandatory)][string]$OutDir, [switch]$Embedded)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..\..").Path
if (Test-Path -LiteralPath $OutDir) { throw 'Укажи новую папку' }
$dir = (New-Item -ItemType Directory -Path $OutDir).FullName
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs = 'System','System.Core','System.Drawing','System.Windows.Forms','System.Security',
    'System.IO.Compression.FileSystem','System.Web.Extensions','System.ServiceProcess','System.Xaml',
    'WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework' |
    ForEach-Object { "/r:$fw\$_.dll" }
$extra = @()
if ($Embedded) { $extra = @('/define:VSTRAIVANIE', "$root\Vstraivanie.cs", "$root\VstraivanieStaroe.cs") }
& "$fw\csc.exe" /nologo /codepage:65001 /target:exe /main:WindowRestoreCheck @refs "/out:$dir\check.exe" @extra "$root\app.cs" "$PSScriptRoot\WindowRestoreCheck.cs"
if ($LASTEXITCODE) { throw 'Сбой сборки проверки' }
$process = Start-Process -FilePath "$dir\check.exe" -WorkingDirectory $dir -WindowStyle Hidden -PassThru -RedirectStandardOutput "$dir\check.log" -RedirectStandardError "$dir\error.log"
"PID $($process.Id)"
if (!$process.WaitForExit(20000)) {
    $process.Kill()
    throw 'Окно проверки не закрылось за 20 секунд'
}
$process.WaitForExit()
Get-Content -LiteralPath "$dir\check.log"
if ($process.ExitCode -ne 0) {
    Get-Content -LiteralPath "$dir\error.log"
    throw 'Ошибка восстановления размера окна'
}
