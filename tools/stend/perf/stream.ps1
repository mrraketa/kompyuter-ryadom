# JVM Android-клиента. Все соединения только с временными портами петли.
param([string]$WorkDir = (Join-Path ([IO.Path]::GetTempPath()) ('ryadom-stream-' + [guid]::NewGuid().ToString('N'))))
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot\..\..\..").Path
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$HOME\Downloads\android-sdk" }
$jdk = "$sdk\jdk\bin"
$jar = "$sdk\platforms\android-35\android.jar"
$src = "$root\ryadom-android\src\ru\raketo4ka\ryadom"
$test = "$root\ryadom-android\test\ru\raketo4ka\ryadom"
$files = @(Get-ChildItem -LiteralPath "$src\net" -Filter '*.java' | ForEach-Object FullName)
$files += @("$src\VideoDec.java", "$src\QSet.java", "$test\TimingCheck.java", "$test\net\StreamCheck.java", "$test\net\IdleCheck.java", "$test\net\CursorCheck.java", "$test\net\RecoveryCheck.java")
New-Item -ItemType Directory -Path $WorkDir | Out-Null
Push-Location -LiteralPath $WorkDir
try {
    & "$jdk\javac.exe" -J-XX:ActiveProcessorCount=1 -J-XX:+UseSerialGC -J-XX:TieredStopAtLevel=1 --release 11 -encoding UTF-8 -cp $jar -d . @files
    if ($LASTEXITCODE) { throw 'Не собраны тесты трансляции' }
    foreach ($name in 'TimingCheck','net.StreamCheck','net.CursorCheck','net.IdleCheck','net.RecoveryCheck') {
        & "$jdk\java.exe" -XX:ActiveProcessorCount=1 -XX:+UseSerialGC -Xmx96m -cp ".;$jar" "ru.raketo4ka.ryadom.$name"
        if ($LASTEXITCODE) { throw "Ошибка в $name" }
    }
} finally { Pop-Location }
