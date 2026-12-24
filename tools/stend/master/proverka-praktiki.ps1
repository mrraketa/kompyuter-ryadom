# Один запуск из учебного окна. В stdout разрешены только PID и итог.
param([string]$Case, [string]$Python, [switch]$WaitForParent)

if ($WaitForParent -and [Console]::ReadLine() -cne 'START') { exit 1 }

$ErrorActionPreference = 'Stop'
$status = 'ERROR'
$work = $null
$gate = $null
$locked = $false

function Test-LocalPath([string]$Path) {
    return $Path -match '^[A-Za-z]:[\\/]' -and [IO.DriveInfo]::new($Path.Substring(0, 3)).DriveType -eq 'Fixed'
}

function Test-FreePort([int]$Port, [switch]$Udp) {
    # Только эксклюзивная привязка на петле, без listen и запросов к владельцу.
    $socket = if ($Udp) {
        [Net.Sockets.Socket]::new('InterNetwork', 'Dgram', 'Udp')
    } else {
        [Net.Sockets.Socket]::new('InterNetwork', 'Stream', 'Tcp')
    }
    try {
        $socket.ExclusiveAddressUse = $true
        $socket.Bind([Net.IPEndPoint]::new([Net.IPAddress]::Loopback, $Port))
        return $true
    } catch [Net.Sockets.SocketException] {
        # Windows также возвращает WSAEACCES при чужой эксклюзивной привязке.
        if ($_.Exception.SocketErrorCode -in 'AddressAlreadyInUse','AccessDenied') { return $false }
        throw
    } finally {
        $socket.Dispose()
    }
}

function Test-PracticePorts {
    # video.py, затем relay_clients.py с константами из proverka-mastera.py.
    # У White, Android и routes.py порт 0, его выбирает сама система.
    if ($Case -in 'Web','Recovery') {
        if (!(Test-FreePort 8796) -or !(Test-FreePort 18796 -Udp)) { return $false }
    }
    if ($Case -eq 'Recovery') {
        foreach ($port in 8790,18381,18382) {
            if (!(Test-FreePort $port)) { return $false }
        }
        if (!(Test-FreePort 18790 -Udp)) { return $false }
    }
    return $true
}

function Invoke-PracticeTool([string]$Exe, [string[]]$Arguments) {
    $info = [Diagnostics.ProcessStartInfo]::new($Exe)
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.WorkingDirectory = $work.FullName
    $info.RedirectStandardInput = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    foreach ($item in $Arguments) { $info.ArgumentList.Add($item) }

    # Только дочерняя среда. Не наследуем прокси, ключи, параметры запуска
    # Java/Node/Python и PYTHONOPTIMIZE, отключающий assert в проверках.
    $vars = $info.Environment
    $vars.Clear()
    foreach ($key in 'SystemRoot','WINDIR','SystemDrive','ComSpec','OS','PATHEXT',
        'USERPROFILE','LOCALAPPDATA','APPDATA','ProgramData','ProgramFiles','ProgramFiles(x86)',
        'ProgramW6432','PROCESSOR_ARCHITECTURE','NUMBER_OF_PROCESSORS') {
        $value = [Environment]::GetEnvironmentVariable($key)
        if ($value) { $vars[$key] = $value }
    }
    # Не искать node и другие программы в сетевых каталогах.
    $localPath = foreach ($dir in ($env:Path -split ';')) {
        $dir = $dir.Trim().Trim('"')
        if (Test-LocalPath $dir) { $dir }
    }
    $vars['Path'] = "$PSHOME;" + ($localPath -join ';')
    foreach ($key in 'TEMP','TMP','TMPDIR') { $vars[$key] = $work.FullName }
    $vars['NO_PROXY'] = '127.0.0.1,localhost,::1'
    $vars['POWERSHELL_TELEMETRY_OPTOUT'] = '1'
    $vars['POWERSHELL_UPDATECHECK'] = 'Off'
    $vars['PYTHONDONTWRITEBYTECODE'] = '1'
    $vars['PYTHONNOUSERSITE'] = '1'
    $vars['ANDROID_SDK_ROOT'] = $sdk
    # Действует и на javac и java, вызванные внутри recovery.
    $vars['JAVA_TOOL_OPTIONS'] = '-XX:ActiveProcessorCount=2 -Xmx384m -Djava.net.useSystemProxies=false -Djava.net.preferIPv4Stack=true'

    $child = [Diagnostics.Process]::Start($info)
    try {
        $child.StandardInput.Close()
        $discard = $child.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
        while ($null -ne ($line = $child.StandardOutput.ReadLine())) {
            # Учитываем только сообщения о старте. Строки об остановке пропускаем.
            if ($line -cmatch '^\s*(?:Test|Android|Windows|(?:srv\.exe|relay\.py)(?: [^,]*,)?) PID ([1-9][0-9]{0,9})$') {
                [Console]::Out.WriteLine('PID ' + $Matches[1])
                [Console]::Out.Flush()
            }
        }
        $child.WaitForExit()
        $null = $discard.GetAwaiter().GetResult()
        if ($child.ExitCode -ne 0) { throw 'check' }
    } finally {
        $child.Dispose()
    }
}

function Invoke-PhonePractice {
    Invoke-PracticeTool $pwshExe @('-NoProfile','-NonInteractive','-File',"$stend\pokaz\check.ps1")
    $android = "$root\ryadom-android"
    $package = 'ru\raketo4ka\ryadom'
    $tests = "$android\test\$package"
    $files = [IO.Directory]::GetFiles("$android\src\$package\net", '*.java')
    $files += "$tests\test\PokazCheck.java"
    $main = 'ru.raketo4ka.ryadom.test.PokazCheck'
    $cp = $work.FullName
    $jar = "$sdk\platforms\android-35\android.jar"
    if ([IO.File]::Exists($jar) -and [IO.File]::Exists("$tests\AdbWifiCheck.java")) {
        # AdbWifiCheck сам вызывает PokazCheck.main, второй запуск не нужен.
        $files += "$tests\AdbWifiCheck.java"
        $main = 'ru.raketo4ka.ryadom.AdbWifiCheck'
        $cp += ";$jar"
    }
    $options = @('--release','11','-encoding','UTF-8','-proc:none','-cp',$cp,
        '-sourcepath',"$android\src;$android\test",'-d',$work.FullName)
    Invoke-PracticeTool "$sdk\jdk\bin\javac.exe" ($options + $files)
    Invoke-PracticeTool "$sdk\jdk\bin\java.exe" @("-Djava.io.tmpdir=$($work.FullName)",'-cp',$cp,$main)
}

try {
    if ($args.Count -or $Case -notin 'Phone','White','Recovery','Web') { throw 'case' }
    if ($Case -ne 'Phone' -and (!(Test-LocalPath $Python) -or [IO.Path]::GetFileName($Python) -ne 'python.exe' -or
        ![IO.File]::Exists($Python))) { throw 'python' }
    if (!(Test-LocalPath $PSScriptRoot) -or !(Test-LocalPath ([IO.Path]::GetTempPath())) -or
        !(Test-LocalPath $env:USERPROFILE)) { throw 'path' }
    $stend = [IO.Path]::GetFullPath("$PSScriptRoot\..")
    $root = [IO.Path]::GetFullPath("$stend\..\..")
    $pwshExe = "$PSHOME\pwsh.exe"
    $sdk = "$env:USERPROFILE\Downloads\android-sdk"

    # Даже два окна не запускают проверки одновременно.
    $gate = [Threading.Mutex]::new($false, 'Local\Ryadom.Praktika')
    try { $locked = $gate.WaitOne(0) } catch [Threading.AbandonedMutexException] { $locked = $true }
    if (!$locked -or !(Test-PracticePorts)) {
        $status = 'BUSY'
    } else {
        $work = [IO.Directory]::CreateTempSubdirectory('ryadom-practice-')
        $null = switch ($Case) {
            'Phone' { Invoke-PhonePractice }
            'White' { Invoke-PracticeTool $Python @('-B','-X','utf8',"$stend\white-ip\check.py") }
            default {
                $mode = if ($Case -eq 'Web') { '-WebOnly' } else { '-WithRelay' }
                Invoke-PracticeTool $pwshExe @('-NoProfile','-NonInteractive','-File',
                    "$stend\recovery\check.ps1",'-Python',$Python,$mode)
            }
        }
        $status = 'OK'
    }
} catch {
    $status = 'ERROR'
} finally {
    if ($work) {
        try {
            $tmpRoot = [IO.Path]::TrimEndingDirectorySeparator([IO.Path]::GetFullPath([IO.Path]::GetTempPath()))
            $actual = (Resolve-Path -LiteralPath $work.FullName -ErrorAction Stop).ProviderPath
            if ($actual -ne $work.FullName -or [IO.Path]::GetDirectoryName($actual) -ne $tmpRoot -or
                $work.Name -notlike 'ryadom-practice-*' -or ($work.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
                throw 'temp'
            }
            $work.Delete($true)
        } catch { $status = 'ERROR' }
    }
    try {
        if ($locked) { $gate.ReleaseMutex() }
    } catch { $status = 'ERROR' }
    finally { if ($gate) { $gate.Dispose() } }
}
[Console]::Out.WriteLine("END $status")
if ($status -eq 'OK') { exit 0 }
exit 1
