# Локальная проверка раздачи текущих клиентов. PowerShell 7. Ничего не устанавливает.
# EtalonApk — отдельный доверенный APK прежнего выпуска для сверки сертификата.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$App,
    [Parameter(Mandatory)][string]$EtalonApk,
    [string]$Sdk = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:USERPROFILE\Downloads\android-sdk" }),
    [string]$PcExe,
    [string]$PcManifest
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$app = (Resolve-Path -LiteralPath $App).ProviderPath
$names = 'ryadom-pc.exe','ryadom-pc.exe.man','ryadom-pc.exe.sig','ryadom-pc.json','ryadom.apk','ryadom.json'
$items = @(Get-ChildItem -Force -LiteralPath $app)
if ($items.Count -ne $names.Count -or ($items | Where-Object {
    $_.PSIsContainer -or ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $_.Name -cnotin $names
})) { throw 'В папке app должны быть только шесть файлов раздачи, без ссылок и вложенных папок' }

function Test-Info([string]$File, [string]$Binary, [string]$Url, [int]$Code, [string]$Name) {
    $info = Get-Content -LiteralPath $File -Raw -Encoding UTF8 | ConvertFrom-Json -AsHashtable
    if ($info.Count -ne 4 -or $info.url -cne $Url -or $info.code -ne $Code -or $info.name -cne $Name -or
        $info.size -ne (Get-Item -LiteralPath $Binary).Length) { throw "Сведения о версии или размере не совпадают для $Url" }
}

function Test-WindowsPackage([string]$Exe, [string]$Manifest, [string]$Product) {
    $lines = [IO.File]::ReadAllLines($Manifest)
    $p = $lines[0].Split('|')
    if ($lines.Count -ne 2 -or $p.Count -ne 5 -or $p[0] -cne $Product -or $p[1] -notmatch '^[1-9]\d*$' -or $p[4] -notin '1','2') {
        throw 'Некорректный манифест Windows'
    }
    $key = if ($p[4] -eq '1') { 'update_public.txt' } else { 'update_backup_public.txt' }
    $parts = [IO.File]::ReadAllText("$root\.keys\$key").Trim().Split(':')
    $params = [Security.Cryptography.RSAParameters]::new()
    $params.Modulus = [Convert]::FromBase64String($parts[0])
    $params.Exponent = [Convert]::FromBase64String($parts[1])
    $rsa = [Security.Cryptography.RSA]::Create()
    try {
        $rsa.ImportParameters($params)
        $alg = [Security.Cryptography.HashAlgorithmName]::SHA256
        $pad = [Security.Cryptography.RSASignaturePadding]::Pkcs1
        if (!$rsa.VerifyData([Text.Encoding]::UTF8.GetBytes($lines[0]),[Convert]::FromBase64String($lines[1]),$alg,$pad)) {
            throw 'Подпись манифеста не подтверждена'
        }
        $data = [IO.File]::ReadAllBytes($Exe)
        if ($data.Length -ne [long]$p[2] -or [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($data)) -ne $p[3]) {
            throw 'Файл Windows не совпадает с подписанным манифестом'
        }
        if (($Product -eq 'laptop' -or (Test-Path -LiteralPath "$Exe.sig")) -and ($p[4] -ne '1' -or !$rsa.VerifyData($data,[Convert]::FromBase64String([IO.File]::ReadAllText("$Exe.sig")),$alg,$pad))) {
            throw 'Подпись для прежних версий Windows не подтверждена'
        }
    } finally { $rsa.Dispose() }
    return [int]$p[1]
}
$version = Test-WindowsPackage "$app\ryadom-pc.exe" "$app\ryadom-pc.exe.man" 'laptop'
$src = [IO.File]::ReadAllText("$root\ryadom-windows\ryadom.cs")
if ($version -ne [int]([regex]::Match($src,'public const int Version = (\d+);').Groups[1].Value)) { throw 'Версия ноутбука отличается от исходника' }
Test-Info "$app\ryadom-pc.json" "$app\ryadom-pc.exe" '/pc.exe' $version "$version"
Write-Output "Ноутбук $version. Сверены версия, размер, обе подписи и SHA-256."

$bt = "$Sdk\build-tools\35.0.0"
function Get-ApkSigner([string]$File) {
    $result = & "$Sdk\jdk\bin\java.exe" -jar "$bt\lib\apksigner.jar" verify --print-certs $File 2>&1
    $cert = @($result | Select-String '^Signer #\d+ certificate SHA-256 digest: ([a-f0-9]{64})$')
    if ($LASTEXITCODE -or $cert.Count -ne 1) { throw 'Не удалось проверить подпись APK' }
    return $cert[0].Matches[0].Groups[1].Value
}
$apk = "$app\ryadom.apk"
$ref = (Resolve-Path -LiteralPath $EtalonApk).ProviderPath
if ($ref -eq $apk -or (Get-FileHash -LiteralPath $ref).Hash -eq (Get-FileHash -LiteralPath $apk).Hash) { throw 'Для сравнения нужен отдельный доверенный выпуск Android' }
if ((Get-ApkSigner $apk) -ne (Get-ApkSigner $ref)) { throw 'Изменился сертификат Android' }
[xml]$manifest = [IO.File]::ReadAllText("$root\ryadom-android\AndroidManifest.xml")
$code = [int]$manifest.manifest.versionCode
$name = $manifest.manifest.versionName
$pkg = $manifest.manifest.package
$badging = & "$bt\aapt2.exe" dump badging $apk 2>&1
if ($LASTEXITCODE -or !$badging[0].ToString().StartsWith("package: name='$pkg' versionCode='$code' versionName='$name'")) {
    throw 'Номер, имя версии или пакет Android отличаются от исходника'
}
Test-Info "$app\ryadom.json" $apk '/app.apk' $code $name
Write-Output "Android $name. Сверены пакет, версия, размер, подпись и сертификат."
if ($PcExe -or $PcManifest) {
    if (!$PcExe -or !$PcManifest) { throw 'Для сверки ПК нужны программа и её манифест' }
    $ver = Test-WindowsPackage (Resolve-Path -LiteralPath $PcExe).ProviderPath (Resolve-Path -LiteralPath $PcManifest).ProviderPath 'pc'
    Write-Output "ПК $ver. Размер и SHA-256 совпали с подписанным манифестом."
}
