# Проверяет разметку на учебных данных. Нужна отдельно собранная копия программы.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string] $Exe,
    [Parameter(Mandatory)][string] $OutDir
)
$ErrorActionPreference = 'Stop'
$assembly = (Resolve-Path -LiteralPath $Exe).ProviderPath
$output = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutDir)
$fw = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319'
$refs = 'System','System.Core','System.Xaml','WPF\PresentationFramework','WPF\PresentationCore','WPF\WindowsBase' |
    ForEach-Object { "/r:$fw\$_.dll" }
$work = Join-Path ([IO.Path]::GetTempPath()) ('ryadom-pages-' + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $work
$tool = Join-Path $work 'MasterPages.exe'
try {
    & "$fw\csc.exe" /nologo /target:exe "/out:$tool" @refs (Join-Path $PSScriptRoot 'MasterPages.cs')
    if ($LASTEXITCODE) { throw 'Не удалось собрать проверку окна' }
    & $tool $assembly $output
    if ($LASTEXITCODE) { throw 'Проверка окна завершилась с ошибкой' }
} finally {
    if (Test-Path -LiteralPath $tool) { Remove-Item -LiteralPath $tool }
    [IO.Directory]::Delete($work, $false)
}
