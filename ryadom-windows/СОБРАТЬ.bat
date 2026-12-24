@echo off
chcp 866 >nul
rem Сборка <Компьютер рядом> для Windows. Тот же csc из .NET 4, что и у
rem основной программы; ключ unsafe нужен для перевода цветов кадра по указателям.
set "FW=C:\Windows\Microsoft.NET\Framework64\v4.0.30319"
set "OUT=%~dp0Компьютер рядом.exe"
echo Собираю...
"%FW%\csc.exe" /nologo /target:winexe /unsafe "/out:%OUT%" "/win32icon:%~dp0..\app.ico" ^
 "/r:%FW%\WPF\PresentationFramework.dll" "/r:%FW%\WPF\PresentationCore.dll" ^
 "/r:%FW%\WPF\WindowsBase.dll" "/r:%FW%\System.Xaml.dll" ^
 /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /r:System.Security.dll "%~dp0ryadom.cs"
if errorlevel 1 ( echo. & echo ОШИБКА сборки & pause & exit /b )
rem Рядом с exe - ryadom-pc.json: номер версии берём из самого ryadom.cs
rem (const int Version), чтобы он жил в одном месте. Его вместе с exe кладут
rem в папку app программы, и по нему зритель на ноутбуке обновляется сам.
set "SRC=%~dp0ryadom.cs"
set "JSON=%~dp0ryadom-pc.json"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$m=[regex]::Match([IO.File]::ReadAllText($env:SRC),'const int Version = (\d+);'); if(-not $m.Success){exit 1}; $v=[int]$m.Groups[1].Value; $j=[ordered]@{code=$v;name=[string]$v;size=(Get-Item -LiteralPath $env:OUT).Length;url='/pc.exe'} | ConvertTo-Json -Compress; [IO.File]::WriteAllText($env:JSON,$j)"
if errorlevel 1 ( echo. & echo ОШИБКА: не нашёл номер версии в ryadom.cs & pause & exit /b )
echo Готово: %OUT%
echo Номер версии: %JSON%
pause
