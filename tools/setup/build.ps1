# PowerShell 7. По умолчанию временная тестовая подпись, без установки и публикации.
param([Parameter(Mandatory)][string]$App, [Parameter(Mandatory)][string]$EtalonApk,
      [Parameter(Mandatory)][string]$OutDir, [switch]$Release, [switch]$Reuse)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..").ProviderPath
$App = (Resolve-Path -LiteralPath $App).ProviderPath
& "$root\tools\proverit-razdachu.ps1" -App $App -EtalonApk $EtalonApk
if (!$Reuse -and (Test-Path -LiteralPath $OutDir)) {throw 'Укажи новую папку сборки'}
if (!$Reuse) {New-Item -ItemType Directory -Path $OutDir | Out-Null}
$dest = (Resolve-Path -LiteralPath $OutDir).ProviderPath
$pc = "$dest\Телефон на экране.exe"
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs = 'System','System.Core','System.Drawing','System.Windows.Forms','System.Security','System.IO.Compression.FileSystem','System.Web.Extensions','System.ServiceProcess','System.Xaml','WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework' | ForEach-Object {"/r:$fw\$_.dll"}
$clients = 'ryadom.apk','ryadom.json','ryadom-pc.exe','ryadom-pc.json','ryadom-pc.exe.man','ryadom-pc.exe.sig'
$hashes = @($clients | ForEach-Object { $_+'|'+(Get-FileHash -LiteralPath "$App\$_").Hash })
$common = @('/nologo','/target:winexe','/codepage:65001',"/win32icon:$root\app.ico") + $refs
if (!$Reuse) {
    [IO.File]::WriteAllLines("$dest\clients.txt",[string[]]$hashes)
    $res = @('relay.py','setup.sh','wizard.sh','ryadom-relay.service' | ForEach-Object {"/resource:$root\vps\$_,vps.$_"})
    $res += "/resource:$dest\clients.txt,setup.clients"
    # ПК 40 обновляет только exe. В этот подписанный файл включаем и клиентов,
    # иначе на уже установленных ПК Android и ноутбук навсегда останутся старыми.
    $res += $clients | ForEach-Object {"/resource:$App\$_,release.$_"}
    $src = [IO.File]::ReadAllText("$root\app.cs")
    $ver = [int][regex]::Match($src,'public const int Version = (\d+);').Groups[1].Value
    if (!$Release) {
        $testKey = [Security.Cryptography.RSA]::Create(2048)
        $params = $testKey.ExportParameters($false)
        $pub = [Convert]::ToBase64String($params.Modulus) + ':' + [Convert]::ToBase64String($params.Exponent)
        $src = $src.Replace([IO.File]::ReadAllText("$root\.keys\update_public.txt").Trim(),$pub)
        if (!$src.Contains($pub)) {throw 'Не установлен временный открытый ключ'}
    }
    [IO.File]::WriteAllText("$dest\app.cs",$src)
    & "$fw\csc.exe" @common @res "/out:$pc" "$dest\app.cs"
    if ($LASTEXITCODE) {throw 'Сборка программы ПК'}
    if ($Release) {
        & "$root\tools\podpisat.ps1" -Exe $pc -Programma pc -Versiya $ver -Iskhodnik "$dest\app.cs"
    } else {
        $data = [IO.File]::ReadAllBytes($pc)
        $line = "pc|$ver|$($data.Length)|$((Get-FileHash -LiteralPath $pc).Hash)|1"
        function Get-FixtureSignature([byte[]]$bytes) {
            [Convert]::ToBase64String($testKey.SignData($bytes,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1))
        }
        [IO.File]::WriteAllText("$pc.sig",(Get-FixtureSignature $data))
        [IO.File]::WriteAllLines("$pc.man",[string[]]@($line,(Get-FixtureSignature ([Text.Encoding]::UTF8.GetBytes($line)))))
        $testKey.Dispose()
    }
} elseif (Compare-Object $hashes ([IO.File]::ReadAllLines("$dest\clients.txt"))) {throw 'Состав клиентов изменился'}
if ($Release) {
    if ([IO.File]::ReadAllText("$dest\app.cs") -cne [IO.File]::ReadAllText("$root\app.cs")) {throw 'Исходник ПК изменён'}
    & "$root\tools\proverit-razdachu.ps1" -App $App -EtalonApk $EtalonApk -PcExe $pc -PcManifest "$pc.man"
    # Файлы для прямого обновления клиентов. Не берем каталог установленной программы,
    # txt, адреса, параметры тестового канала или настройки какого-либо пользователя.
    $v = [int]([IO.File]::ReadAllLines("$pc.man")[0].Split('|')[1])
    $android = Get-Content -LiteralPath "$App\ryadom.json" -Raw | ConvertFrom-Json
    $laptop = Get-Content -LiteralPath "$App\ryadom-pc.json" -Raw | ConvertFrom-Json
    $pack = [Reflection.Assembly]::Load([IO.File]::ReadAllBytes($pc))
    foreach ($file in $clients) {
        $stream = $pack.GetManifestResourceStream("release.$file")
        if (!$stream) {throw "В обновлении нет $file"}
        try {
            if ((Get-FileHash -InputStream $stream).Hash -ne (Get-FileHash -LiteralPath "$App\$file").Hash) {
                throw "В обновлении осталась другая версия $file"
            }
        } finally {$stream.Dispose()}
    }
    $feed = "$dest\github"
    if (!(Test-Path -LiteralPath $feed)) {New-Item -ItemType Directory -Path $feed | Out-Null}
    if ((Get-Item -LiteralPath $feed).Attributes -band [IO.FileAttributes]::ReparsePoint) {throw 'Нужна папка без ссылок'}
    $meta = [ordered]@{ release=$v; android=$android.code; androidSize=$android.size
        androidSha=(Get-FileHash -LiteralPath "$App\ryadom.apk").Hash.ToLowerInvariant()
        laptop=$laptop.code; laptopSize=$laptop.size }
    foreach ($file in 'ryadom.apk','ryadom-pc.exe','ryadom-pc.exe.man') {
        if ($Reuse) {
            if ((Get-FileHash -LiteralPath "$feed\$file").Hash -ne (Get-FileHash -LiteralPath "$App\$file").Hash) {throw "Изменился $file"}
        } else {[IO.File]::Copy("$App\$file","$feed\$file")}
    }
    $manifestText = $meta | ConvertTo-Json -Compress
    if (!$Reuse) {[IO.File]::WriteAllText("$feed\clients.json",$manifestText)}
    if ([IO.File]::ReadAllText("$feed\clients.json") -cne $manifestText -or @(Get-ChildItem -LiteralPath $feed -Force).Count -ne 4) {
        throw 'Проверь комплект обновлений для GitHub'
    }
}
$payload = @("/resource:$pc,setup.pc","/resource:$pc.sig,setup.sig","/resource:$pc.man,setup.man",
    "/resource:$root\LICENSE,setup.license","/resource:$root\THIRD-PARTY-NOTICES.md,setup.notices")
$payload += $clients | ForEach-Object {"/resource:$App\$_,setup.$_"}
$exe = if ($Release) {"$dest\Установить Компьютер рядом.exe"} else {"$dest\TestSetup.exe"}
if ($Release -and $Reuse -and (Test-Path -LiteralPath "$exe.man")) {
    throw 'Установщик этой версии уже подписан. Используй исходный файл.'
}
$manifest = '<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0"><trustInfo xmlns="urn:schemas-microsoft-com:asm.v3"><security><requestedPrivileges><requestedExecutionLevel level="asInvoker" uiAccess="false"/></requestedPrivileges></security></trustInfo></assembly>'
[IO.File]::WriteAllText("$dest\setup.manifest",$manifest)
& "$fw\csc.exe" @common @payload /r:Microsoft.CSharp.dll /main:SetupWindow "/win32manifest:$dest\setup.manifest" "/out:$exe" "$dest\app.cs" "$PSScriptRoot\Setup.cs"
if ($LASTEXITCODE) {throw 'Сборка установщика'}
if ($Release) {
    & "$root\tools\podpisat.ps1" -Exe $exe -Programma setup -Versiya $v -Iskhodnik "$dest\app.cs"
    # Для выдачи файла в Телеграм опубликуй рядом с ним Kompyuter-Ryadom-Setup.exe.man.
}
"Готово $exe"

