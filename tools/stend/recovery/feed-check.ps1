# Собираем только стенд. Сетевые запросы делает лишь явный -Live после публикации.
param([Parameter(Mandatory)][string]$Build,[Parameter(Mandatory)][string]$OutDir,[switch]$Live)
$ErrorActionPreference='Stop'
$Build=(Resolve-Path -LiteralPath $Build).ProviderPath
if(Test-Path -LiteralPath $OutDir){throw 'Укажи новую папку'}
$source=[IO.File]::ReadAllText("$Build\app.cs")
$ver=[int][regex]::Match($source,'public const int Version = (\d+);').Groups[1].Value
if($ver -lt 2){throw 'Нет версии'}
$fw="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs='System','System.Core','System.Drawing','System.Windows.Forms','System.Security','System.IO.Compression.FileSystem','System.Web.Extensions','System.ServiceProcess','System.Xaml','WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework' | ForEach-Object {"/r:$fw\$_.dll"}
foreach($installed in @(($ver-1),$ver)){
    if($Live -and $installed -eq $ver){continue}
    $lab=(New-Item -ItemType Directory -Path "$OutDir\$installed").FullName
    [IO.File]::WriteAllText("$lab\app.cs",$source.Replace("public const int Version = $ver;","public const int Version = $installed;"))
    & "$fw\csc.exe" /nologo /codepage:65001 /main:FeedCheck /target:exe @refs "/out:$lab\Check.exe" "$lab\app.cs" "$PSScriptRoot\FeedCheck.cs"
    if($LASTEXITCODE){throw 'Сборка проверки обновлений'}
    $cmd=@("$Build\Телефон на экране.exe","$ver")
    if($Live){$cmd+='live'}
    & "$lab\Check.exe" @cmd
    if($LASTEXITCODE){throw 'Проверка канала обновлений'}
}