# Проверка реального маршрута /update на 127.0.0.1. Не устанавливает службу.
param([Parameter(Mandatory)][string]$Previous,[Parameter(Mandatory)][string]$Build,
      [Parameter(Mandatory)][string]$OutDir,[switch]$FixtureKey,[switch]$CorruptSignature,
      [string]$Clients,[string]$OldClients,[switch]$LocalClients)
$ErrorActionPreference="Stop"
$previousDir=(Resolve-Path -LiteralPath $Previous).ProviderPath
$newDir=(Resolve-Path -LiteralPath $Build).ProviderPath
if (Test-Path -LiteralPath $OutDir){throw 'Нужна новая папка'}
$work=(New-Item -ItemType Directory -Path $OutDir).FullName
$name='Телефон на экране.exe'
$exe=Join-Path $work $name
$package=Join-Path "$work\update" $name
if(Get-NetTCPConnection -LocalPort 8796 -State Listen -ErrorAction SilentlyContinue){throw '8796 занят'}
New-Item -ItemType Directory -Path "$work\program","$work\txt","$work\update" | Out-Null
$files = [ordered]@{'app.apk'='ryadom.apk'; 'app.json'='ryadom.json'; 'pc.exe'='ryadom-pc.exe';
                   'pc.man'='ryadom-pc.exe.man'; 'pc.sig'='ryadom-pc.exe.sig'; 'pc.json'='ryadom-pc.json'}
if ($Clients) {
    if (!$OldClients -or $CorruptSignature) {throw 'Для смены канала нужен предыдущий комплект и успешное обновление'}
    New-Item -ItemType Directory "$work\app" | Out-Null
    foreach ($file in $files.Values) { Copy-Item -LiteralPath "$OldClients\$file" -Destination "$work\app\$file" }
    if ($LocalClients) {New-Item -ItemType File "$work\txt\updates-local.only" | Out-Null}
}
foreach($tool in @('adb.exe','ffmpeg.exe','scrcpy.exe')) {New-Item -ItemType File -Path "$work\program\$tool" | Out-Null}
if($FixtureKey){
    # Только для неподписанного тестового пакета. Берём тот же открытый тестовый ключ.
    $before=[IO.File]::ReadAllText("$previousDir\app.cs")
    $after=[IO.File]::ReadAllText("$newDir\app.cs")
    $pattern='public const string UpdPub =\s*"([^"]+)";'
    $pub1=[regex]::Match($before,$pattern).Groups[1].Value
    $pub2=[regex]::Match($after,$pattern).Groups[1].Value
    if(!$pub1 -or !$pub2 -or $pub1 -ceq $pub2){throw 'Нет отдельного ключа стенда'}
    [IO.File]::WriteAllText("$work\old.cs",$before.Replace($pub1,$pub2))
    $fw="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
    $refs='System','System.Core','System.Drawing','System.Windows.Forms','System.Security','System.IO.Compression.FileSystem','System.Web.Extensions','System.ServiceProcess','System.Xaml','WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework' | ForEach-Object {"/r:$fw\$_.dll"}
    & "$fw\csc.exe" /nologo /codepage:65001 /target:winexe @refs "/out:$exe" "$work\old.cs"
    if ($LASTEXITCODE) {throw 'Нет предыдущей сборки'}
}else{
    foreach($suffix in @("",".sig",".man")){Copy-Item -LiteralPath "$previousDir\$name$suffix" -Destination "$exe$suffix"}
}
foreach($suffix in @("",".sig",".man")){Copy-Item -LiteralPath "$newDir\$name$suffix" -Destination "$package$suffix"}
if($CorruptSignature){[IO.File]::WriteAllText("$package.sig","invalid")}
$prior=(Get-FileHash -LiteralPath $exe).Hash
$target=(Get-FileHash -LiteralPath $package).Hash
if($prior -eq $target){throw 'Нужны разные версии'}
function Get-LocalRyadom {
    $owners=@(Get-NetTCPConnection -State Listen -LocalPort 8796 -ErrorAction SilentlyContinue)
    if(!$owners){return 0}
    if ($owners.Count -ne 1 -or $owners[0].LocalAddress -ne '127.0.0.1'){throw 'Проверить изоляцию'}
    $proc=Get-Process -Id $owners[0].OwningProcess -ErrorAction SilentlyContinue
    if(!$proc){return 0}
    if($proc.Path -ine $exe){throw 'Чужой процесс на стенде'}
    try{
        if((Invoke-WebRequest -Uri 'http://127.0.0.1:8796/hello' -TimeoutSec 2 -NoProxy).StatusCode -eq 204){return $proc.Id}
    }catch{}
    return 0
}
try{
    $old=Start-Process -FilePath $exe -ArgumentList '--port 8796 --find-port 18796 --no-input --chasti-url http://127.0.0.1:1' -WorkingDirectory $work -PassThru -WindowStyle Hidden
    $wait=[Diagnostics.Stopwatch]::StartNew()
    while(!(Get-LocalRyadom) -and !$old.HasExited -and $wait.Elapsed.TotalSeconds -lt 17){Start-Sleep -Milliseconds 250}
    if((Get-LocalRyadom) -ne $old.Id){throw 'Первая версия не ответила'}
    "До обновления PID $($old.Id), 127.0.0.1:8796, /hello 204"
    $wait.Restart()
    $res=Invoke-WebRequest -Uri 'http://127.0.0.1:8796/update' -Method POST -TimeoutSec 5 -NoProxy
    # Начиная с ПК 35 неверная подпись может быть отклонена до перезапуска.
    # Для старых версий ниже остаётся строгая проверка действительного отката.
    if($CorruptSignature -and $res.StatusCode -eq 200 -and $res.Content -ceq 'файл .sig не соответствует обновлению'){
        if($old.HasExited -or (Get-LocalRyadom) -ne $old.Id -or (Get-FileHash -LiteralPath $exe).Hash -ne $prior){
            throw 'После отказа изменилась рабочая копия'
        }
        if(!$FixtureKey){
            foreach($suffix in @('.sig','.man')){
                if((Get-FileHash -LiteralPath "$exe$suffix").Hash -ne (Get-FileHash -LiteralPath "$previousDir\$name$suffix").Hash){
                    throw 'Изменилась подпись прежнего выпуска'
                }
            }
        }
        "Повреждённая подпись отклонена до подмены. Сохранились PID $($old.Id), файлы и ответ HTTP 204"
        return
    }
    if($res.StatusCode -ne 200 -or $res.Content -notmatch '^ok$'){throw 'Обновление отклонено'}
    if(!$old.WaitForExit(10000)){throw 'Прежняя версия не вышла'}
    $marker=if($CorruptSignature){'ОБНОВЛЕНИЕ НЕ ВСТАЛО, ВЕРНУЛ ПРЕЖНЮЮ'}else{'ОБНОВЛЕНИЕ ВСТАЛО'}
    do{
        Start-Sleep -Milliseconds 250
        # Позднее уведомление может повторить текст события, но без PID запуска.
        $result=Get-Content -LiteralPath "$work\txt\start.txt" -Encoding utf8 -Tail 40 | Where-Object {$_ -cmatch ([regex]::Escape($marker)+' \[pid=\d+\]')} | Select-Object -Last 1
    }while(!$result -and $wait.Elapsed.TotalSeconds -lt 45)
    $newId=Get-LocalRyadom
    if(!$result -or !$newId -or !$result.Contains("[pid=$newId]")){throw 'Нет подтверждения новой копии'}
    $installed=(Get-FileHash -LiteralPath $exe).Hash
    $versionDir=if($CorruptSignature){$previousDir}else{$newDir}
    $version=[regex]::Match([IO.File]::ReadAllText("$versionDir\app.cs"),'public const int Version = (\d+);').Groups[1].Value
    if(!$version -or [IO.File]::ReadAllText("$work\txt\upd-max.txt").Trim() -ne $version){throw 'Не совпал номер принятой версии'}
    if($CorruptSignature){
        if($installed -ne $prior -or !(Test-Path -LiteralPath "$package.failed")){throw 'Не подтверждён откат'}
    } else {
        if($installed -ne $target -or (Get-FileHash -LiteralPath "$exe.bak").Hash -ne $prior){throw 'Не совпали файлы'}
        foreach($suffix in @('.sig','.man')){
            if((Get-FileHash -LiteralPath "$exe$suffix").Hash -ne (Get-FileHash -LiteralPath "$newDir\$name$suffix").Hash){throw 'Не обновлена подпись'}
        }
    }
    if ($Clients) {
        $channel = if ($LocalClients) {'local'} else {'github'}
        $expected = if ($LocalClients) {$OldClients} else {$Clients}
        foreach ($path in $files.Keys) {
            $file = $files[$path]
            $got = "$work\received-$path"
            $r = Invoke-WebRequest "http://127.0.0.1:8796/$path" -NoProxy -TimeoutSec 5 -PassThru -OutFile $got
            if ($path.EndsWith('.json') -and [string]$r.Headers['X-Ryadom-Updates'] -cne $channel) {
                throw "Сменился канал $path"
            }
            if ((Get-FileHash -LiteralPath $got).Hash -ne (Get-FileHash -LiteralPath "$expected\$file").Hash) {
                throw "Чужой или устаревший пакет $path"
            }
            if ((Get-FileHash -LiteralPath "$work\app\$file").Hash -ne (Get-FileHash -LiteralPath "$OldClients\$file").Hash) {
                throw "Затёрт локальный файл $path"
            }
            "OK $channel $path"
        }
        if (!$LocalClients) {
            $feed = Get-Content -LiteralPath "$newDir\github\clients.json" -Raw | ConvertFrom-Json
            if ([string]$feed.release -cne $version) {throw 'Выпуск клиентов не совпадает с версией ПК'}
        }
        & "$PSScriptRoot\channels.ps1" -Build $newDir -OutDir "$work\check-clients" -Channel $channel -Expected $expected
    }
    "После обновления PID $newId, 127.0.0.1:8796, /hello 204"
    $result
} finally {
    # Только процессы из уникальной папки этого запуска.
    foreach($p in (Get-Process -Name 'Телефон на экране','swap' -ErrorAction SilentlyContinue)){
        if($p.Path -in @($exe,"$work\update\swap.exe")){
            if($p.Path -ieq "$work\update\swap.exe" -and $p.WaitForExit(3000)){continue}
            if(!$p.HasExited){$p.Kill();[void]$p.WaitForExit(5000)}
            "Завершён процесс стенда PID $($p.Id)"
        }
    }
}
