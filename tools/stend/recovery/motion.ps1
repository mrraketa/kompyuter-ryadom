# Только искусственные кадры. Ни одного окна или подключения к рабочему ПК.
param(
    [Parameter(Mandatory=$true)][string]$HostExe,
    [Parameter(Mandatory=$true)][string]$ViewerExe,
    [Parameter(Mandatory=$true)][string]$Ffmpeg
)
$ErrorActionPreference='Stop'
$fw="C:\Windows\Microsoft.NET\Framework64\v4.0.30319"
$dir=[IO.Directory]::CreateTempSubdirectory("ryadom-motion-")
$ff=(Get-Item -LiteralPath $Ffmpeg).FullName
Copy-Item -LiteralPath $ViewerExe -Destination "$dir\viewer.bin"
Copy-Item -LiteralPath $HostExe -Destination "$dir\host.bin"
Copy-Item -LiteralPath "$PSScriptRoot\MotionProbe.cs" -Destination "$dir\Probe.cs"
Push-Location $dir.FullName
try{
 & "$fw\csc.exe" /nologo /target:exe /out:Probe.exe Probe.cs
 if($LASTEXITCODE){throw 'compile'}
 foreach($mode in 'h264','ivf'){
 $enc=if($mode -eq 'h264'){@('-c:v','libx264','-preset','ultrafast','-tune','zerolatency','-x264-params','aud=1')}else{@('-c:v','libaom-av1','-cpu-used','8','-still-picture','0')}
 & $ff -hide_banner -v error -nostdin -f lavfi -i 'testsrc2=s=320x180:r=25:d=1' -frames:v 12 @enc -threads 1 -g 1 -f $mode "frame.$mode"
 if($LASTEXITCODE){throw 'FFmpeg'}
 }
 & "$dir\Probe.exe" 2>&1
 if ($LASTEXITCODE){throw 'probe'}
}finally{Pop-Location}
Get-Date -Format s
