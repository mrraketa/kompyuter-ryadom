# Подпись выкладываемого exe закрытым ключом обновлений. Один вызов кладёт рядом с exe два файла:
#   <exe>.sig — подпись байтов exe (RSA-2048, SHA-256, base64). Её проверяют прежние версии
#               ПК и ноутбука, поэтому только основным ключом 1.
#   <exe>.man — манифест: строка «программа|номер|размер|sha256|ключ» и под ней её подпись.
#               Новые версии без него не ставят, а номер не больше своего не примут.
# Запуск: powershell -ExecutionPolicy Bypass -File podpisat.ps1 "путь\к.exe" pc|laptop|setup [номер] [-Klyuch 2]
#   pc — программа ПК («Телефон на экране.exe» в update\), laptop — программа ноутбука (app\ryadom-pc.exe).
#   Номер можно не писать — возьмётся из исходника (Upd.Version в app.cs, Program.Version в ryadom.cs);
#   указанный не совпал с исходником — отказ: значит, exe собран не из того, что думаешь.
#   Номер меньше прошлого подписанного (.keys\podpisano.txt) — отказ: забыл поднять Version.
# Закрытый ключ хранится зашифрованным DPAPI (расшифрует только этот пользователь Windows):
#   при первом запуске update_private.xml шифруется в update_private.dpapi, дальше подпись — из него.
#   Незашифрованный xml скрипт не удаляет: это делает владелец, проверив подпись из .dpapi.
#   -Klyuch 2 — запасной ключ (update_backup_private.*), если основной украли или потеряли.
#   -Klyuchi — другая папка ключей (для проверки на стенде), -Iskhodnik — другой исходник.
param(
    [Parameter(Mandatory = $true)][string]$Exe,
    [Parameter(Mandatory = $true)][ValidateSet('pc', 'laptop', 'setup')][string]$Programma,
    [int]$Versiya = 0,
    [ValidateSet(1, 2)][int]$Klyuch = 1,
    [string]$Klyuchi = (Join-Path $PSScriptRoot '..\.keys'),
    [string]$Iskhodnik = ''
)
$ErrorActionPreference = 'Stop'
$Programma = $Programma.ToLowerInvariant()
Add-Type -AssemblyName System.Security
if (-not (Test-Path -LiteralPath $Exe)) { throw "нет файла: $Exe" }
$Exe = (Resolve-Path -LiteralPath $Exe).Path
$Klyuchi = (Resolve-Path -LiteralPath $Klyuchi).Path
$data = [IO.File]::ReadAllBytes($Exe)

# 1. Та ли программа. Подписать exe ноутбука как ПК (или наоборот) — значит поставить
# людям не ту программу. Отличаем по строкам внутри (UTF-16, с чётного или нечётного
# байта): имя службы есть только у ПК.
$u = [Text.Encoding]::Unicode
$text = $u.GetString($data) + "`n" + $u.GetString($data, 1, $data.Length - 1)
$estPc = $text.Contains('TelefonNaEkrane.Agent')
# Установщик содержит и сам ПК, и клиент. Не позволяем подписать его как один из них.
$setup = [Text.Encoding]::ASCII.GetString($data).Contains("setup.pc" + [char]0)
if ($setup -ne ($Programma -eq 'setup')) { throw 'Назначение установщика и файла обновления не совпало' }
if ($setup) {
    $assembly = [Reflection.Assembly]::Load($data)
    if ($assembly.EntryPoint.DeclaringType.Name -ne 'SetupWindow') { throw 'Нет точки входа установщика' }
    $pc = Join-Path (Split-Path -Parent $Exe) 'Телефон на экране.exe'
    foreach ($item in @{'setup.pc'=$pc; 'setup.man'="$pc.man"; 'setup.sig'="$pc.sig"}.GetEnumerator()) {
        $stream = $assembly.GetManifestResourceStream($item.Key)
        if (!$stream) {throw "Нет ресурса $($item.Key)"}
        try {
            if ((Get-FileHash -InputStream $stream).Hash -ne (Get-FileHash -LiteralPath $item.Value).Hash) {
                throw 'ПК в установщике не совпал со сборкой'
            }
        } finally { $stream.Dispose() }
    }
}
if ($Programma -eq 'pc' -and -not $estPc) { throw "это не программа ПК (в exe нет службы TelefonNaEkrane): $Exe" }
if ($Programma -eq 'laptop' -and ($estPc -or -not $text.Contains('RyadomWin/'))) { throw "это не программа ноутбука: $Exe" }
$text = $null

# 2. Номер версии — из исходника.
if ($Iskhodnik -eq '') {
    $Iskhodnik = if ($Programma -ne 'laptop') { Join-Path $PSScriptRoot '..\app.cs' } else { Join-Path $PSScriptRoot '..\ryadom-windows\ryadom.cs' }
}
$m = [regex]::Match([IO.File]::ReadAllText($Iskhodnik), 'const int Version = (\d+);')
if (-not $m.Success) { throw "не нашёл номер версии (const int Version) в $Iskhodnik" }
$vIsh = [int]$m.Groups[1].Value
if ($Versiya -eq 0) { $Versiya = $vIsh }
elseif ($Versiya -ne $vIsh) { throw "номер $Versiya, а в исходнике $vIsh ($Iskhodnik) — exe собран не из него?" }

$sha = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($data)).Replace('-', '').ToLowerInvariant()

# 3. Номер не меньше прошлого подписанного: иначе новые версии обновление не примут.
$zhurnal = Join-Path $Klyuchi 'podpisano.txt'
if (Test-Path -LiteralPath $zhurnal) {
    foreach ($s in [IO.File]::ReadAllLines($zhurnal)) {
        $p = $s.Split(' ')
        if ($p.Length -lt 3 -or $p[0] -ne $Programma) { continue }
        $v = [int]$p[1]
        if ($Versiya -lt $v) { throw "номер $Versiya меньше уже подписанного $v для $Programma — подними Version в исходнике и пересобери" }
        if ($Versiya -eq $v -and $p[2] -ne $sha) { throw "номер $Versiya для $Programma уже подписан для другого exe — подними Version в исходнике и пересобери" }
    }
}

# 4. Закрытый ключ — из зашифрованного DPAPI файла; его нет — зашифровать xml.
$imya = if ($Klyuch -eq 1) { 'update' } else { 'update_backup' }
$xml = Join-Path $Klyuchi "${imya}_private.xml"
$dp = Join-Path $Klyuchi "${imya}_private.dpapi"
$pubFile = Join-Path $Klyuchi "${imya}_public.txt"
$ent = [Text.Encoding]::UTF8.GetBytes('ryadom-update-key')
$scope = [Security.Cryptography.DataProtectionScope]::CurrentUser
if (-not (Test-Path -LiteralPath $pubFile)) { throw "нет открытого ключа ${Klyuch}: $pubFile" }
$pub = [IO.File]::ReadAllText($pubFile).Trim()
function Svoy($r) {
    $pp = $r.ExportParameters($false)
    return ([Convert]::ToBase64String($pp.Modulus) + ':' + [Convert]::ToBase64String($pp.Exponent)) -eq $pub
}
if (-not (Test-Path -LiteralPath $dp)) {
    if (-not (Test-Path -LiteralPath $xml)) { throw "нет закрытого ключа ${Klyuch}: ни $dp, ни $xml (создаётся раз, лежит вне репозитория)" }
    $b = [IO.File]::ReadAllBytes($xml)
    $t = [System.Security.Cryptography.RSA]::Create()
    $t.FromXmlString([Text.Encoding]::UTF8.GetString($b).TrimStart([char]0xFEFF))
    if (-not (Svoy $t)) { throw "закрытый ключ $xml не от открытого $pubFile — не шифрую" }
    $t.Dispose()
    [IO.File]::WriteAllBytes($dp, [Security.Cryptography.ProtectedData]::Protect($b, $ent, $scope))
    [Array]::Clear($b, 0, $b.Length)
    "закрытый ключ $Klyuch зашифрован: $dp"
}
if (Test-Path -LiteralPath $xml) {
    Write-Warning "рядом лежит НЕЗАШИФРОВАННЫЙ ключ $xml. Подпись из $dp работает (этот запуск — она) — удали его сам или унеси на флешку."
}
$plain = [Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($dp), $ent, $scope)
$rsa = [System.Security.Cryptography.RSA]::Create()
$rsa.FromXmlString([Text.Encoding]::UTF8.GetString($plain).TrimStart([char]0xFEFF))
[Array]::Clear($plain, 0, $plain.Length)
if (-not (Svoy $rsa)) { throw "ключ из $dp не от открытого $pubFile" }

# 5. Подписи. Манифест сверяем сразу — так же, как будет проверять программа.
$h = [System.Security.Cryptography.HashAlgorithmName]::SHA256
$pad = [System.Security.Cryptography.RSASignaturePadding]::Pkcs1
if ($Programma -eq 'setup') {
    # Установщик нельзя применить как обновление, в том числе в старой версии.
    if (Test-Path -LiteralPath "$Exe.sig") { throw 'У установщика не должно быть подписи старого формата' }
} elseif ($Klyuch -eq 1) {
    $sig = $rsa.SignData($data, $h, $pad)
    [IO.File]::WriteAllText("$Exe.sig", [Convert]::ToBase64String($sig))
    "подписано: $Exe.sig"
} else {
    Write-Warning "запасным ключом .sig не делаю: прежние версии знают только ключ 1 и такое обновление не поставят."
}
$stroka = "$Programma|$Versiya|$($data.Length)|$sha|$Klyuch"
$sb = [Text.Encoding]::UTF8.GetBytes($stroka)
$ms = $rsa.SignData($sb, $h, $pad)
if (-not $rsa.VerifyData($sb, $ms, $h, $pad)) { throw "подпись манифеста не сошлась" }
[IO.File]::WriteAllText("$Exe.man", $stroka + "`n" + [Convert]::ToBase64String($ms) + "`n", (New-Object System.Text.UTF8Encoding($false)))
$rsa.Dispose()
"манифест: $Exe.man ($stroka)"

# 6. Запомнить номер: следующий подписанный должен быть не меньше.
$ost = @()
if (Test-Path -LiteralPath $zhurnal) { $ost = @([IO.File]::ReadAllLines($zhurnal) | Where-Object { -not $_.StartsWith("$Programma ") }) }
[IO.File]::WriteAllLines($zhurnal, [string[]]($ost + "$Programma $Versiya $sha"))
