param([Parameter(Mandatory)][string]$OutDir)
$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot\..\..\..").ProviderPath
$dir=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutDir)
if(Test-Path -LiteralPath $dir){throw "Нужна чистая папка $dir"}
New-Item -ItemType Directory -Path $dir | Out-Null
$fw="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs='System','System.Core','System.Drawing','System.Windows.Forms','System.Security','System.IO.Compression.FileSystem','System.Web.Extensions','System.ServiceProcess','System.Xaml','WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework' | ForEach-Object {"/r:$fw\$_.dll"}
$files=@("$root\app.cs","$root\tools\setup\Setup.cs")
& "$fw\csc.exe" /nologo /codepage:65001 /main:RareCheck /target:exe @refs "/out:$dir\Rare.exe" @files "$PSScriptRoot\RareCheck.cs"
if($LASTEXITCODE){throw 'Сборка'}
& "$dir\Rare.exe" | Tee-Object -FilePath "$dir\log.txt"
if($LASTEXITCODE){throw 'Проверка'}