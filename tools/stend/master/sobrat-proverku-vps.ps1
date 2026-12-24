# Настоящая проверка двух портов VPS. Только сборка и автономные тесты, без входа.
param([Parameter(Mandatory)][string]$Destination)
$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot\..\..\..").ProviderPath
$out=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Destination)
$null=New-Item -ItemType Directory -Force -Path $out
$fw="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$csc="$fw\csc.exe"
$refs='System','System.Core','System.Xaml','WPF\PresentationFramework','WPF\PresentationCore',
    'WPF\WindowsBase','System.Drawing','System.Web.Extensions','System.Windows.Forms',
    'System.ServiceProcess','System.IO.Compression.FileSystem','System.Security' |
    ForEach-Object { "/r:$fw\$_.dll" }
$opts=@('/nologo','/codepage:65001','/platform:x64','/optimize+',"/win32icon:$root\app.ico")+
    $refs+@("$root\app.cs","$PSScriptRoot\VpsCheck.cs")
$checks=Join-Path $out 'VpsCheckTests.exe'
$exe=Join-Path $out 'Компьютер рядом — проверка VPS.exe'
& $csc /target:exe /main:VpsCheckTests "/out:$checks" @opts "$PSScriptRoot\VpsCheckTests.cs"
if($LASTEXITCODE){throw 'Ошибка сборки тестов'}
& $checks $out
if($LASTEXITCODE){throw 'Остановлено на тестах'}
$bash="$env:ProgramFiles\Git\bin\bash.exe"
if(Test-Path -LiteralPath $bash) {
    Push-Location $out
    try {
        # Подставное ss: проверяются обе команды и все состояния, реальные порты не читаются.
        $cases=@'
ss() {
  [ "$#" = 3 ] && [ "$1 $2" = "-H -ltn" ] || return 2
  case "$3" in
    'sport = :443') flag=1 ;;
    'sport = :8443') flag=2 ;;
    *) return 2 ;;
  esac
  [ "$fault" = "$flag" ] && return 1
  if (( mask & flag )); then echo busy; fi
  return 0
}
for fault in 0 1 2; do
  for mask in 0 1 2 3; do
    (source ./ports.sh)
    code=$?
    want=$((fault ? 80 : 84+mask))
    [ "$code" = "$want" ] || exit 1
  done
done
echo 'Passed: 12 shell tests'
'@
        [IO.File]::WriteAllText((Join-Path $out 'ports-test.sh'),$cases.Replace("`r",""),[Text.UTF8Encoding]::new($false))
        & $bash --noprofile --norc ./ports-test.sh
        if($LASTEXITCODE){throw 'Ошибка логики проверки портов'}
    } finally { Pop-Location }
} else { Write-Warning 'Git Bash не найден. Выполнена только проверка Windows.' }
& $csc /target:winexe /main:MasterWindow "/out:$exe" @opts
if($LASTEXITCODE){throw 'Ошибка сборки окна проверки'}
Write-Output $exe
