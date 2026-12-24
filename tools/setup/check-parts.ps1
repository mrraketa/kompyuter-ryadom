# -Online загружает компоненты из интернета. -Archives использует проверенные архивы.
# -Faults обрывает и искажает передачу на локальном стенде с Node.js.
param([Parameter(Mandatory)][string]$Installer,[Parameter(Mandatory,ParameterSetName='Cached')][string]$Archives,
      [Parameter(ParameterSetName='Cached')][switch]$Faults,
      [Parameter(Mandatory,ParameterSetName='Online')][switch]$Online,[Parameter(Mandatory)][string]$OutDir)
$ErrorActionPreference = 'Stop'
$Installer=(Resolve-Path -LiteralPath $Installer).ProviderPath
$root=(Resolve-Path "$PSScriptRoot\..\..").ProviderPath
$src=[IO.File]::ReadAllText("$root\app.cs")
if (Test-Path -LiteralPath $OutDir) {throw 'Нужна новая папка проверки'}
$lab=(New-Item -ItemType Directory -Path $OutDir).FullName
if ($Online) { $Archives='--online' } else { $Archives=(Resolve-Path -LiteralPath $Archives).ProviderPath }
$parts = [regex]::Matches($src,'Url = "(https://github\.com/[^"]+\.zip)",\s+Size = (\d+), Sha = "([a-f0-9]{64})"')
if ($parts.Count -ne 2) {throw 'Изменился список архивов'}
foreach ($m in $parts) {
    if ($Online) { continue }
    $zip = Join-Path $Archives ([IO.Path]::GetFileName($m.Groups[1].Value))
    if ((Get-FileHash -LiteralPath $zip).Hash -ne $m.Groups[3].Value) {throw "Не совпал архив $zip"}
}
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refs = 'System','System.Core','System.Xaml','WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework' | ForEach-Object {"/r:$fw\$_.dll"}
& "$fw\csc.exe" /nologo /codepage:65001 @refs "/out:$lab\SetupCheck.exe" "$PSScriptRoot\SetupCheck.cs"
if ($LASTEXITCODE) {throw 'Не удалось собрать проверку'}
if (!$Faults) {
    & "$lab\SetupCheck.exe" $Installer $lab $Archives
    if ($LASTEXITCODE) {throw 'Не прошла проверка установки'}
    return
}
$server=(Resolve-Path "$PSScriptRoot\..\stend\poddelka-chastey.js").ProviderPath
$log="$lab\transfer.log"
$port=Get-Random -Minimum 20000 -Maximum 48000
$node=Start-Process -FilePath node.exe -ArgumentList @(('"'+$server+'"'), $port, ('"'+$Archives+'"')) -WindowStyle Hidden -PassThru -RedirectStandardOutput $log -RedirectStandardError "$lab\node.err"
try {
    for($i=0;$i -lt 50 -and !$node.HasExited;$i++){
        if((Get-Content -LiteralPath $log -Raw) -match "127\.0\.0\.1:$port"){break}
        Start-Sleep -Milliseconds 100
    }
    if($node.HasExited -or $i -eq 50){throw 'Тестовый сервер не запустился'}
    & "$lab\SetupCheck.exe" $Installer $lab $Archives "http://127.0.0.1:$port"
    if($LASTEXITCODE){throw 'Не прошла проверка после обрыва'}
    $requests=Get-Content -LiteralPath $log -Raw
    foreach($p in $parts) {
        $file=[regex]::Escape([IO.Path]::GetFileName($p.Groups[1].Value))
        if($requests -notmatch "cut $file range=bytes=[1-9]\d*-"){throw "Нет докачки $file"}
    }
    if($requests -notmatch 'bad .+ range=-'){throw 'Не проверена подмена'}
    Write-Output 'OK Оба архива докачаны с ненулевого смещения'
} finally {
    if(!$node.HasExited){$node.Kill(); $node.WaitForExit()}
}

