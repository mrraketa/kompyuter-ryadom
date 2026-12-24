# Проверяем выбор адреса и заголовки прямо в тестовой сборке, без подключения к роутеру.
$ErrorActionPreference = 'Stop'
$path = (Get-Location).ProviderPath
if ($path -notmatch '[\\/]ryadom-stend[\\/]recovery-[0-9a-f]{32}$' -or !(Test-Path -LiteralPath 'synthetic.flag')) {
    throw 'Только из check.ps1 в одноразовой папке'
}
$srv = [Reflection.Assembly]::LoadFile("$path\Телефон на экране.exe").GetType('PhoneCast.Srv', $true)
$flags = [Reflection.BindingFlags]'NonPublic,Static'
$pass = $srv.GetMethod('Pass',$flags)
$conn = [Activator]::CreateInstance($pass.GetParameters()[0].ParameterType)
function Test-PageSite([string]$hostLine, [bool]$gateway, [string]$forward, [string]$expected) {
    $head = "GET / HTTP/1.1`r`nHost: $hostLine`r`n$forward`r`n`r`n"
    $site = $srv.GetMethod('RequestSite',$flags).Invoke($null, @($head,$false,$gateway,'https://main.example.org/'))
    if (!$expected) {
        if ($null -ne $site) {throw 'Ожидался отказ от некорректного адреса'}
        return
    }
    if ($site.AbsoluteUri -ne "$expected/") {throw "Неверно определён адрес для $expected"}
    $srv.GetField('curSite',$flags).SetValue($null,$site)
    $origin = "Origin: $expected`r`nSec-Fetch-Site: same-origin`r`n"
    if (!$srv.GetMethod('OwnPage',$flags).Invoke($null,@($origin,$true))) {throw "Не принят свой адрес $expected"}
    $buffer = [IO.MemoryStream]::new()
    try {
        if (!$pass.Invoke($null,@($conn,$buffer,'fixture'))) {throw 'Не сформирован ответ'}
        $reply = [Text.Encoding]::ASCII.GetString($buffer.ToArray())
        if ($reply.Contains('; Secure') -ne $expected.StartsWith('https:')) {throw "Неверная отметка Secure для $expected"}
        $buffer.SetLength(0)
        $srv.GetMethod('HtmlReply',$flags).Invoke($null, @($buffer,'<script></script>',$false))
        $policy = [Text.Encoding]::ASCII.GetString($buffer.ToArray())
        $ws = $expected -replace '^http','ws'
        if (!$policy.Contains("connect-src 'self' $ws`r`n")) {throw "Политика канала для $expected"}
    } finally { $buffer.Dispose() }
}
$via = "X-Forwarded-Host: old.example.org, alias.example.org:443`r`nX-Forwarded-Proto: https"
Test-PageSite '127.0.0.1:8796' $false $via 'http://127.0.0.1:8796'
Test-PageSite 'localhost:8796' $false '' 'http://localhost:8796'
Test-PageSite 'main.example.org' $true '' 'https://main.example.org'
Test-PageSite 'alias.example.org:443' $true '' 'https://alias.example.org'
Test-PageSite '192.0.2.1:8796' $true 'X-Forwarded-Proto: https' 'https://main.example.org'
Test-PageSite '192.0.2.1:8796' $true $via 'https://alias.example.org'
Test-PageSite 'main.example.org:80' $true 'X-Forwarded-Proto: http' 'http://main.example.org'
Test-PageSite 'alias.example.org:8443' $true 'X-Forwarded-Proto: https' 'https://alias.example.org:8443'
Test-PageSite 'example.org/path' $false '' ''
Test-PageSite '192.0.2.1:8796' $true 'X-Forwarded-Host: *.example.org' ''
Write-Output 'Адрес страницы, HTTPS, два домена, политика канала и cookie OK'
