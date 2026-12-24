# Вызывает update-loopback.ps1 на изолированной копии ПК после смены версии.
param([Parameter(Mandatory)][string]$Build,[Parameter(Mandatory)][string]$OutDir,
      [Parameter(Mandatory)][ValidateSet('local','github')][string]$Channel,[Parameter(Mandatory)][string]$Expected)
$ErrorActionPreference='Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..\..").ProviderPath
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:USERPROFILE\Downloads\android-sdk" }
$dir = (New-Item -ItemType Directory -Path $OutDir).FullName
$feed = (Resolve-Path -LiteralPath "$Build\github").ProviderPath
$v = Get-Content -LiteralPath "$feed\clients.json" -Raw | ConvertFrom-Json
$android = Get-Content -LiteralPath "$Expected\ryadom.json" -Raw | ConvertFrom-Json
$laptop = Get-Content -LiteralPath "$Expected\ryadom-pc.json" -Raw | ConvertFrom-Json
$files = @(Get-ChildItem -LiteralPath "$root\ryadom-android\src\ru\raketo4ka\ryadom\net" -Filter '*.java' | ForEach-Object { $_.FullName })
& "$sdk\jdk\bin\javac.exe" -encoding UTF-8 -d $dir @files "$PSScriptRoot\Channels.java"
if ($LASTEXITCODE) {throw 'Сборка теста Android'}
& "$sdk\jdk\bin\java.exe" -cp $dir ru.raketo4ka.ryadom.net.Channels $feed $v.release $Channel $android.code
if ($LASTEXITCODE) {throw 'Канал Android'}
# Подменяем исключительно получение данных с GitHub в отдельном исходнике стенда.
$src=[IO.File]::ReadAllText("$root\ryadom-windows\ryadom.cs")
$a=$src.IndexOf("    static Resp Asset(string part, int limit)")
$b=$src.IndexOf("    internal static Dictionary<string,object> ReleaseInfo(")
if ($a -lt 0 -or $b -lt $a) {throw 'Не найдена граница подмены GitHub'}
$code=$src.Substring(0,$a)+'    static Resp Asset(string part, int limit) { return Channels.Asset(part,limit); }'+[Environment]::NewLine+$src.Substring($b)
$code=[regex]::Replace($code,'public const int Version = \d+;','public const int Version = 1;')
if (!$code.Contains('public const int Version = 1;')) {throw 'Не установлена тестовая версия'}
[IO.File]::WriteAllText("$dir\client.cs",$code)
$refs = 'System','System.Core','System.Drawing','System.Web.Extensions','System.Security','System.Xaml','WPF\PresentationFramework','WPF\PresentationCore','WPF\WindowsBase' | ForEach-Object {"/r:$fw\$_.dll"}
& "$fw\csc.exe" /nologo /target:exe /unsafe /define:RYADOM_STEND /main:Channels /codepage:65001 "/out:$dir\Check.exe" @refs "$dir\client.cs" "$PSScriptRoot\Channels.cs"
if ($LASTEXITCODE) {throw 'Сборка теста ноутбука'}
& "$dir\Check.exe" $feed $v.release $Channel $laptop.code
if ($LASTEXITCODE) {throw 'Канал ноутбука'}
