# Собранный пакет tools\setup\build.ps1. Нет обращения к установленной службе и рабочим портам.
param([Parameter(Mandatory)][string]$Build,[Parameter(Mandatory)][string]$OutDir,[string]$Previous)
$ErrorActionPreference='Stop'
$Build=(Resolve-Path -LiteralPath $Build).ProviderPath
if(Test-Path -LiteralPath $OutDir){throw 'Укажи пустую новую папку для проверки'}
$lab=(New-Item -ItemType Directory -Path $OutDir).FullName
$fw="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs='System','System.Core','System.Drawing','System.Windows.Forms','System.Security','System.IO.Compression.FileSystem','System.Web.Extensions','System.ServiceProcess','System.Xaml','WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework' | ForEach-Object {"/r:$fw\$_.dll"}
& "$fw\csc.exe" /nologo /codepage:65001 /main:UpdateCheck /target:exe @refs "/out:$lab\Check.exe" "$Build\app.cs" "$PSScriptRoot\UpdateCheck.cs"
if ($LASTEXITCODE) {throw 'Сбой компиляции проверки'}
$arguments=@("$Build\Телефон на экране.exe",$lab)
if($Previous){
    if(Get-NetTCPConnection -LocalPort 8796 -State Listen -ErrorAction SilentlyContinue){throw '8796 занят'}
    $arguments+=(Resolve-Path -LiteralPath "$Previous\Телефон на экране.exe").ProviderPath
}
& "$lab\Check.exe" @arguments
if ($LASTEXITCODE) {throw 'Не пройдена проверка согласованного обновления'}
