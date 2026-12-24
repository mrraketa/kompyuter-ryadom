param(
  [Parameter(Mandatory = $true)][string]$Exe,   # собранная программа (копируется в папки стенда как srv.exe)
  [string]$Sluchai = 'svyazka,pusto,podmena,obryv',
  [string]$Polnaya = '',                         # полная папка program для случая «связка» (не пишется)
  [int]$Zhdat = 240,                             # сколько секунд ждать раскладки
  [int]$Port = 8792,
  [int]$PortPoddelki = 18792
)
# Проверка загрузки частей (scrcpy с adb, ffmpeg) на проверочной копии — см.
# PhoneCast.Chasti в app.cs. Версии, адреса и хэши берутся из app.cs.
#   pusto   — копия без program: окно, скачивание с официальных страниц, файлы
#             совпали с официальным архивом, ffmpeg/scrcpy/adb запускаются;
#   podmena — подставной сервер отдаёт архив с одним изменённым байтом: отказ,
#             в program ничего не попало, скачанное удалено;
#   obryv   — подставной сервер рвёт первую отдачу на середине: продолжение по Range;
#   svyazka — program — связка на полную папку: окна нет, ничего не пишется.
# Правила стенда (.claude\skills\ryadom-stend): папки в %TEMP%\ryadom-stend,
# гасим только свои PID, связку снимаем cmd /c rmdir до удаления папки.
$ErrorActionPreference = 'Stop'
$stend = Join-Path $env:TEMP 'ryadom-stend'
$dl = Join-Path $stend 'zagruzka-dl'
$etalon = Join-Path $stend 'zagruzka-x'
$app = Join-Path $PSScriptRoot '..\..\app.cs'
$fails = 0
function Ok([bool]$c, [string]$what) { if ($c) { Write-Output "  ДА   $what" } else { Write-Output "  НЕТ  $what"; $script:fails++ } }
function Sha([string]$f) { return (Get-FileHash $f -Algorithm SHA256).Hash.ToLower() }

# Части из app.cs: адрес, размер, хэш.
$src = [IO.File]::ReadAllText((Resolve-Path $app), [Text.Encoding]::UTF8)
$chasti = @([regex]::Matches($src, 'Url = "(https://[^"]+)",\s*Size = (\d+), Sha = "([0-9a-f]{64})"') | ForEach-Object {
  [pscustomobject]@{ Url = $_.Groups[1].Value; Size = [long]$_.Groups[2].Value; Sha = $_.Groups[3].Value; Name = ($_.Groups[1].Value -split '/')[-1] } })
if ($chasti.Count -lt 2) { throw "в app.cs не нашлись части (Url/Size/Sha)" }

# Эталон: официальные архивы (curl, хэш сверен с app.cs), распакованные .NET.
Add-Type -AssemblyName System.IO.Compression.FileSystem
New-Item -ItemType Directory -Force -Path $dl, $etalon | Out-Null
$want = @{}
foreach ($c in $chasti) {
  $z = Join-Path $dl $c.Name
  if (-not (Test-Path $z) -or (Sha $z) -ne $c.Sha) { curl.exe -s -L -m 600 -o $z $c.Url }
  if ((Sha $z) -ne $c.Sha) { throw "официальный архив $($c.Name) не совпал с хэшем из app.cs" }
  $x = Join-Path $etalon ([IO.Path]::GetFileNameWithoutExtension($c.Name))
  if (-not (Test-Path $x)) { [IO.Compression.ZipFile]::ExtractToDirectory($z, $x) }
  $top = @(Get-ChildItem $x -Directory)[0].FullName
  if ($c.Name -like 'scrcpy-*') { Get-ChildItem $top -File | ForEach-Object { $want[$_.Name] = Sha $_.FullName } }
  elseif ($c.Name -like 'ffmpeg-*') { $want['ffmpeg.exe'] = Sha (Join-Path $top 'bin\ffmpeg.exe') }
}

$kopii = New-Object System.Collections.ArrayList
$poddelka = $null
function PoddelkaStop() { if ($script:poddelka -and -not $script:poddelka.HasExited) { Stop-Process -Id $script:poddelka.Id -Force; $script:poddelka.WaitForExit(5000) | Out-Null } }
trap {
  Write-Output "СБОЙ ПРОВЕРКИ: $_"
  foreach ($k in $kopii) { if (-not $k.HasExited) { Stop-Process -Id $k.Id -Force } }
  PoddelkaStop
  exit 99
}

function Novaya([string]$name, [string]$svyazka) {
  $d = Join-Path $stend $name
  if (Test-Path $d) {
    $pr = Join-Path $d 'program'
    if ((Test-Path $pr) -and ((Get-Item $pr -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { cmd /c rmdir "$pr" | Out-Null }
    Remove-Item -Recurse -Force $d
  }
  New-Item -ItemType Directory -Path $d | Out-Null
  Copy-Item $Exe (Join-Path $d 'srv.exe')
  if ($svyazka) { New-Item -ItemType Junction -Path (Join-Path $d 'program') -Target $svyazka | Out-Null }
  return $d
}

function Zhurnal([string]$d) {
  $f = Join-Path $d 'txt\start.txt'
  if (Test-Path $f) { return [IO.File]::ReadAllText($f, [Text.Encoding]::UTF8) } else { return '' }
}
function Chasti([string]$j) { return ($j -split "`n" | Where-Object { $_ -match 'части:' } | ForEach-Object { '       | ' + $_.Trim() }) }

# Копия на $Port; ждём, пока $gotovo не вернёт true или не выйдет срок.
# Окно загрузки узнаём по заголовку главного окна процесса.
function Progon([string]$d, [string[]]$extra, [scriptblock]$gotovo, [int]$sek) {
  $p = Start-Process -FilePath (Join-Path $d 'srv.exe') -ArgumentList (@('--port', "$Port", '--no-input') + $extra) -PassThru
  [void]$script:kopii.Add($p)
  $okno = ''
  $t = [Diagnostics.Stopwatch]::StartNew()
  while ($t.Elapsed.TotalSeconds -lt $sek) {
    Start-Sleep -Milliseconds 300
    $q = Get-Process -Id $p.Id -ErrorAction SilentlyContinue
    if ($q -eq $null) { break }
    if ($q.MainWindowTitle) { $okno = $q.MainWindowTitle }
    if (& $gotovo) { break }
  }
  return @{ P = $p; Okno = $okno; Sek = [int]$t.Elapsed.TotalSeconds }
}
function Pogasit($r) { if (-not $r.P.HasExited) { Stop-Process -Id $r.P.Id -Force; $r.P.WaitForExit(5000) | Out-Null } }
function Itog([string]$d) { return (Zhurnal $d) -match 'части: (готово|не скачалось|отменено)' }

function Sverka([string]$d) {
  $bad = @()
  foreach ($k in $want.Keys) {
    $f = Join-Path $d "program\$k"
    if (-not (Test-Path $f)) { $bad += "$k нет" } elseif ((Sha $f) -ne $want[$k]) { $bad += "$k другой" }
  }
  return $bad
}

function PoddelkaStart([string]$imya) {
  $log = Join-Path $stend "zagruzka-poddelka-$imya.log"
  if (Test-Path $log) { Remove-Item $log }
  $script:poddelka = Start-Process -FilePath node -ArgumentList @((Join-Path $PSScriptRoot 'poddelka-chastey.js'), "$PortPoddelki", "`"$dl`"") -PassThru -RedirectStandardOutput $log -WindowStyle Hidden
  Start-Sleep -Milliseconds 800
  return $log
}
function PoddelkaLog([string]$log) {
  $fs = New-Object IO.FileStream($log, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
  try { return (New-Object IO.StreamReader($fs, [Text.Encoding]::UTF8)).ReadToEnd() } finally { $fs.Dispose() }
}

foreach ($s in $Sluchai.Split(',')) {
  switch ($s.Trim()) {
    'pusto' {
      Write-Output "== Копия без папки program: скачать с официальных страниц, сверить, разложить"
      $d = Novaya 'zagruzka' ''
      $r = Progon $d @() { Itog $d } $Zhdat
      $j = Zhurnal $d
      Ok ($r.Okno -like '*нужные части*') "появилось окно загрузки (заголовок: '$($r.Okno)')"
      Ok ($j -match 'части: готово') "в журнале «части: готово» (за $($r.Sek) с)"
      $bad = Sverka $d
      Ok ($bad.Count -eq 0) "все $($want.Count) файлов в program совпали с официальными архивами по SHA-256"
      if ($bad.Count) { Write-Output ("       " + ($bad -join '; ')) }
      Ok (-not (Test-Path (Join-Path $d 'program-zagruzka'))) "временная папка убрана"
      $pr = Join-Path $d 'program'
      if (Test-Path (Join-Path $pr 'ffmpeg.exe')) {
        $ff = Join-Path $pr 'ffmpeg.exe'
        $v = (& $ff -hide_banner -version 2>&1 | Select-Object -First 1) -join ''
        Ok ($v -like 'ffmpeg version *') "ffmpeg -version: $v"
        $enc = (& $ff -hide_banner -encoders 2>&1) -join "`n"
        $nado = 'h264_nvenc', 'av1_nvenc', 'h264_qsv', 'h264_amf', 'libx264', 'libopus'
        Ok (@($nado | Where-Object { $enc -notmatch " $_ " }).Count -eq 0) ("кодеры на месте: " + ($nado -join ', '))
        Ok ((& $ff -hide_banner -filters 2>&1) -join "`n" -match ' ddagrab ') "захват ddagrab на месте"
      } else { Ok $false "ffmpeg.exe в program" }
      if (Test-Path (Join-Path $pr 'scrcpy.exe')) {
        $v = (& (Join-Path $pr 'scrcpy.exe') --version 2>&1 | Select-Object -First 1) -join ''
        Ok ($v -like 'scrcpy *') "scrcpy --version: $v"
        $v = (& (Join-Path $pr 'adb.exe') version 2>&1 | Select-Object -First 2) -join ' / '
        Ok ($v -like 'Android Debug Bridge*') "adb version: $v"
      } else { Ok $false "scrcpy.exe в program" }
      Ok ($j -notmatch '\\Users\\') "в журнале нет путей с именем пользователя"
      Pogasit $r
      Chasti $j
    }
    'podmena' {
      Write-Output "== Подмена: тот же размер, один байт другой — отказ, ничего не разложено"
      $log = PoddelkaStart 'podmena'
      $d = Novaya 'zagruzka-podmena' ''
      $r = Progon $d @('--chasti-url', "http://127.0.0.1:$PortPoddelki/bad") { Itog $d } $Zhdat
      $j = Zhurnal $d
      Ok ($j -match 'части: scrcpy[^\r\n]*SHA-256 НЕ сошёлся') "scrcpy: «SHA-256 НЕ сошёлся» в журнале"
      Ok ($j -match 'части: ffmpeg[^\r\n]*SHA-256 НЕ сошёлся') "ffmpeg: «SHA-256 НЕ сошёлся» в журнале"
      Ok ($j -match 'части: не скачалось') "итог «не скачалось»"
      $pr = Join-Path $d 'program'
      Ok (-not (Test-Path (Join-Path $pr 'scrcpy.exe')) -and -not (Test-Path (Join-Path $pr 'ffmpeg.exe'))) "в program не попало ни scrcpy.exe, ни ffmpeg.exe"
      $left = @(Get-ChildItem (Join-Path $d 'program-zagruzka') -Recurse -File -ErrorAction SilentlyContinue)
      Ok ($left.Count -eq 0) "скачанное удалено (файлов во временной папке: $($left.Count))"
      Ok ($r.Okno -like '*нужные части*') "окно загрузки было (заголовок: '$($r.Okno)')"
      Pogasit $r
      PoddelkaStop
      Chasti $j
      (PoddelkaLog $log) -split "`n" | Where-Object { $_.Trim() } | ForEach-Object { '       > ' + $_.Trim() }
    }
    'obryv' {
      Write-Output "== Обрыв на середине — продолжение с места обрыва, итог сверен"
      $log = PoddelkaStart 'obryv'
      $d = Novaya 'zagruzka-obryv' ''
      $r = Progon $d @('--chasti-url', "http://127.0.0.1:$PortPoddelki/cut") { Itog $d } $Zhdat
      $j = Zhurnal $d
      Pogasit $r
      PoddelkaStop
      $pl = PoddelkaLog $log
      Ok ($pl -match 'оборвал на') "подставной сервер оборвал первую отдачу"
      Ok ($pl -match 'range=bytes=\d+-') "программа попросила продолжение (Range)"
      Ok ($j -match 'продолжаю') "в журнале «продолжаю»"
      Ok ($j -match 'части: готово') "итог «готово»"
      $bad = Sverka $d
      Ok ($bad.Count -eq 0) "после обрыва файлы в program совпали с официальными"
      if ($bad.Count) { Write-Output ("       " + ($bad -join '; ')) }
      Chasti $j
      $pl -split "`n" | Where-Object { $_.Trim() } | ForEach-Object { '       > ' + $_.Trim() }
    }
    'svyazka' {
      Write-Output "== Связка на полную папку program — окна нет, ничего не пишется"
      if (-not $Polnaya -or -not (Test-Path (Join-Path $Polnaya 'ffmpeg.exe'))) { Write-Output "  пропущено: не задана полная папка (-Polnaya)"; continue }
      $d = Novaya 'zagruzka-svyazka' $Polnaya
      $r = Progon $d @() { $false } 12
      $j = Zhurnal $d
      Ok ($r.Okno -eq '') "окон у копии нет (заголовок: '$($r.Okno)')"
      Ok ($j -match 'части: всё на месте') "в журнале «части: всё на месте»"
      Ok (-not (Test-Path (Join-Path $d 'program-zagruzka'))) "временной папки нет"
      Pogasit $r
      cmd /c rmdir (Join-Path $d 'program') | Out-Null
      Ok (-not (Test-Path (Join-Path $d 'program'))) "связка снята"
      Chasti $j
    }
  }
}
Write-Output ($(if ($fails -eq 0) { 'ИТОГ: всё сошлось' } else { "ИТОГ: не сошлось $fails" }))
exit $fails
