# Сборка в отдельную папку, не меняет рабочую программу.
Set-Location -LiteralPath (Resolve-Path (Join-Path $PSScriptRoot '..\..\..'))
$ErrorActionPreference='Stop'
$dir=Join-Path $PWD '_workspace\vps\wizard30\hosting'
$null=New-Item -ItemType Directory -Force $dir
$fw='C:\Windows\Microsoft.NET\Framework64\v4.0.30319'
$refs='System','System.Core','System.Xaml','WPF\PresentationFramework','WPF\PresentationCore','WPF\WindowsBase' | ForEach-Object {"/r:$fw\$_.dll"}
$libs='System.Drawing','System.Web.Extensions','System.Windows.Forms','System.ServiceProcess','System.IO.Compression.FileSystem','System.Security'|ForEach-Object {"/r:$fw\$_.dll"}
$rs='relay.py','setup.sh','wizard.sh','ryadom-relay.service' |ForEach-Object {"/resource:vps\$_,vps.$_"}
& "$fw\csc.exe" /nologo /target:winexe /win32icon:app.ico "/out:$dir\PC.exe" @refs @libs @rs '/define:RYADOM_HOSTING' app.cs tools\stend\master\Hosting.cs
if($LASTEXITCODE){throw 'compile app'}
& "$fw\csc.exe" /nologo /target:winexe /win32icon:app.ico /platform:x64 "/out:$dir\FirstRun.exe" @refs ".\tools\stend\master\FirstRun.cs"
if($LASTEXITCODE){throw 'compile launcher'}
"Готово $dir"
