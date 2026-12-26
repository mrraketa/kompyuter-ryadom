# Сборка приложения «Компьютер рядом» без Gradle: aapt2 -> javac -> d8 -> zip -> zipalign -> apksigner.
# Результат: out\ryadom.apk и out\ryadom.json ({"code","name","size","url"}) — их раздаёт программа как /app.apk и /app.json.
# Запуск: powershell -ExecutionPolicy Bypass -File "<папка исходников>\ryadom-android\СОБРАТЬ.ps1" [-Ustanovit]
#   Пути: Android SDK — $env:ANDROID_SDK_ROOT, иначе «Загрузки\android-sdk»; adb — $env:RYADOM_ADB,
#   иначе папка program рядом с программой на Рабочем столе.
#   -Ustanovit — после сборки поставить на телефон по adb (телефон подключён кабелем или по Wi-Fi).
param(
    [switch]$Ustanovit
)

$ErrorActionPreference = 'Continue'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$Sdk        = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:USERPROFILE 'Downloads\android-sdk' }
$Proekt     = $PSScriptRoot
$Jdk        = "$Sdk\jdk"
$Bt         = "$Sdk\build-tools\35.0.0"
$AndroidJar = "$Sdk\platforms\android-35\android.jar"
$Adb        = if ($env:RYADOM_ADB) { $env:RYADOM_ADB } else { Join-Path $env:USERPROFILE 'Desktop\Телефон на экране\program\adb.exe' }
$Paket      = 'ru.raketo4ka.ryadom'
$QrCore     = "$Proekt\libs\core-3.5.3.jar"
$QrLicense  = "$Proekt\libs\ZXING-LICENSE.txt"
if (!(Test-Path -LiteralPath $QrLicense) -or !(Test-Path -LiteralPath $QrCore) -or
    (Get-FileHash -LiteralPath $QrCore -Algorithm SHA256).Hash -ne '8D8064C1636FDAEF7189DD9055C7D59950A8940A12F2293956446EC3C109FD82') {
    throw 'Проверь ZXing Core 3.5.3 и его лицензию в libs'
}
$Keystore   = "$Proekt\keystore.jks"
$KsPassFile = "$Proekt\..\.keys\android_ks_pass.dpapi"

# aapt2 и zipalign не открывают пути с русскими буквами («Телефон на экране»), поэтому
# промежуточная сборка идёт во временной папке с латинским путём, а готовый apk — в out\.
$Build = Join-Path ([System.IO.Path]::GetTempPath()) 'ryadom-build'
if ($Build -match '[^\x00-\x7F]') { $Build = 'C:\ryadom-build' }
$Out   = "$Proekt\out"
$Apk   = "$Out\ryadom.apk"
$Json  = "$Out\ryadom.json"

$env:JAVA_HOME = $Jdk
$env:Path = "$Jdk\bin;$env:Path"

function Shag([string]$imya) { Write-Host "== $imya" -ForegroundColor Cyan }
function Proverka([string]$imya) {
    if ($LASTEXITCODE -ne 0) { Write-Host "ОШИБКА на шаге «$imya» (код $LASTEXITCODE)" -ForegroundColor Red; exit 1 }
}

$chasy = [System.Diagnostics.Stopwatch]::StartNew()

# Выпуск должен устанавливаться поверх прежних версий. Никогда не создаём ключ при сборке.
if (!(Test-Path -LiteralPath $Keystore -PathType Leaf)) {
    throw 'Нет keystore.jks. Восстанови ключ из резервной копии. Новый ключ для обновлений не подходит.'
}
if (!$env:RYADOM_KS_PASS -and !(Test-Path -LiteralPath $KsPassFile -PathType Leaf)) {
    throw 'Восстанови защищённый пароль Android или задай RYADOM_KS_PASS.'
}
# Отдельная папка для каждого запуска. Оставляем рабочий APK до успешной проверки.
$Build = $Build + '-' + [Guid]::NewGuid().ToString('N')
New-Item -ItemType Directory -Force "$Build\gen", "$Build\classes", "$Build\dex", $Out -ErrorAction Stop | Out-Null
# 1. Ресурсы: compile -> link (base.apk с манифестом и resources.arsc, плюс R.java)
Shag 'aapt2 compile'
Copy-Item -Recurse -Force "$Proekt\res" "$Build\res"
Copy-Item -Force "$Proekt\AndroidManifest.xml" "$Build\AndroidManifest.xml"
& "$Bt\aapt2.exe" compile --dir "$Build\res" -o "$Build\res.zip"
Proverka 'aapt2 compile'

Shag 'aapt2 link'
& "$Bt\aapt2.exe" link -o "$Build\base.apk" --manifest "$Build\AndroidManifest.xml" -I $AndroidJar `
    --java "$Build\gen" --min-sdk-version 26 --target-sdk-version 35 "$Build\res.zip"
Proverka 'aapt2 link'

# 2. Java -> .class. --release 11 нельзя сочетать с -source/-target/-bootclasspath,
#    а -bootclasspath в JDK 9+ запрещён для target > 8 — поэтому android.jar идёт в -cp.
#    Все предупреждения включены: по нашему коду их быть не должно.
Shag 'javac'
$java = Get-ChildItem -Recurse -Filter *.java "$Proekt\src", "$Build\gen" | ForEach-Object { $_.FullName }
Copy-Item -LiteralPath $QrCore -Destination "$Build\zxing.jar" -ErrorAction Stop
& "$Jdk\bin\javac.exe" --release 11 -encoding UTF-8 -Xlint:all -cp "$AndroidJar;$Build\zxing.jar" -d "$Build\classes" $java
Proverka 'javac'

# 3. .class -> classes.dex
Shag 'd8'
# Классы — одним jar: списком файлов строка d8.bat переросла предел cmd (8191 знак).
& "$Jdk\bin\jar.exe" cf "$Build\classes.jar" -C "$Build\classes" .
Proverka 'jar'
& "$Bt\d8.bat" --release --min-api 26 --lib $AndroidJar --output "$Build\dex" "$Build\classes.jar" "$Build\zxing.jar"
Proverka 'd8'

# 4. Дописываем classes.dex в корень base.apk (.NET ZipArchive; несжатый resources.arsc не трогается)
Shag 'classes.dex -> base.apk'
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$Build\base.apk", [System.IO.Compression.ZipArchiveMode]::Update)
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $QrLicense, 'assets/ZXING-LICENSE.txt', [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$Build\dex\classes.dex", 'classes.dex', [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
} finally { $zip.Dispose() }

# 5. Выравнивание и подпись
Shag 'zipalign'
& "$Bt\zipalign.exe" -f -p 4 "$Build\base.apk" "$Build\aligned.apk"
Proverka 'zipalign'

Shag 'apksigner'
$signer = "$Bt\lib\apksigner.jar"
$prev = $env:RYADOM_KS_PASS
try {
    if (!$prev) {
        Add-Type -AssemblyName System.Security -ErrorAction Stop
        $entropy = [Text.Encoding]::UTF8.GetBytes('ryadom-android-pass')
        $env:RYADOM_KS_PASS = [Text.Encoding]::UTF8.GetString([Security.Cryptography.ProtectedData]::Unprotect(
            [IO.File]::ReadAllBytes($KsPassFile), $entropy, 'CurrentUser'))
    }
    & "$Jdk\bin\java.exe" -jar $signer sign --ks $Keystore --ks-key-alias ryadom --ks-pass env:RYADOM_KS_PASS --key-pass env:RYADOM_KS_PASS --out "$Build\ryadom.apk" "$Build\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw 'Ошибка подписи APK' }
} finally { $env:RYADOM_KS_PASS = $prev }
$cert = & "$Jdk\bin\java.exe" -jar $signer verify --print-certs "$Build\ryadom.apk"
Proverka 'apksigner verify'
$expected = 'e60597ce67533d779513a27459fd37295be5a65f7984c775bd7f4a13ad7849b6'
if (@($cert -match '^Signer #\d+ certificate SHA-256 digest:').Count -ne 1 -or
    $cert -notcontains "Signer #1 certificate SHA-256 digest: $expected") {
    throw 'Сертификат Android отличается от опубликованного. Проверь keystore.jks.'
}
Copy-Item -LiteralPath "$Build\ryadom.apk" -Destination $Apk -Force -ErrorAction Stop
if ((Resolve-Path -LiteralPath $Build).Path -eq $Build -and $Build -match '\\ryadom-build-[a-f0-9]{32}$' -and
    !((Get-Item -LiteralPath $Build).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    Remove-Item -LiteralPath $Build -Recurse -Force
}
# 6. Номер версии для программы на компьютере: по нему приложение узнаёт, что пора обновиться
Shag 'ryadom.json'
$man = Get-Content -Raw -Encoding UTF8 "$Proekt\AndroidManifest.xml"
$code = [int]([regex]::Match($man, 'android:versionCode="(\d+)"').Groups[1].Value)
$name = [regex]::Match($man, 'android:versionName="([^"]*)"').Groups[1].Value
$size = (Get-Item $Apk).Length
$txt = '{"code":' + $code + ',"name":"' + $name + '","size":' + $size + ',"url":"/app.apk"}'
[System.IO.File]::WriteAllText($Json, $txt, (New-Object System.Text.UTF8Encoding($false)))
Write-Host $txt

$chasy.Stop()
Write-Host ("Сборка: {0:N1} с, {1:N0} КБ -> {2}" -f $chasy.Elapsed.TotalSeconds, ($size / 1KB), $Apk) -ForegroundColor Green

if (-not $Ustanovit) { exit 0 }

# 7. Установка на телефон и запуск
Shag 'adb install'
& $Adb install -r $Apk
Proverka 'adb install'
Shag 'adb am start'
& $Adb shell am start -n "$Paket/.MainActivity"
Proverka 'am start'
