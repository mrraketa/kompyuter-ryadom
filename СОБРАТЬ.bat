@echo off
chcp 866 >nul
set "VSTR="
rem Fajly truby (vps\) edut vnutri exe: master "Svoj server" peredayot ih na server sam
set "FW=C:\Windows\Microsoft.NET\Framework64\v4.0.30319"
set "OUT=%~dp0Телефон на экране.exe"
echo Собираю...
if not exist "%~dp0ryadom-windows\obj" mkdir "%~dp0ryadom-windows\obj"
rem Panel drugogo PK sobiraetsya iz togo zhe klienta, v release ego vklyuchaet tools\setup\build.ps1.
set "VIEW=%~dp0ryadom-windows\obj\viewer.exe"
"%FW%\csc.exe" /nologo /target:winexe /unsafe "/out:%VIEW%" ^
 "/r:%FW%\WPF\PresentationFramework.dll" "/r:%FW%\WPF\PresentationCore.dll" ^
 "/r:%FW%\WPF\WindowsBase.dll" "/r:%FW%\System.Xaml.dll" ^
 /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /r:System.Security.dll "%~dp0ryadom-windows\ryadom.cs"
if errorlevel 1 exit /b 1
"%FW%\csc.exe" /nologo /target:winexe "/out:%OUT%" "/resource:%VIEW%,release.ryadom-pc.exe" "/win32icon:%~dp0app.ico" ^
 "/r:%FW%\WPF\PresentationFramework.dll" "/r:%FW%\WPF\PresentationCore.dll" ^
 "/r:%FW%\WPF\WindowsBase.dll" "/r:%FW%\System.Xaml.dll" ^
 "/resource:%~dp0vps\relay.py,vps.relay.py" "/resource:%~dp0vps\setup.sh,vps.setup.sh" "/resource:%~dp0vps\wizard.sh,vps.wizard.sh" "/resource:%~dp0vps\ryadom-relay.service,vps.ryadom-relay.service" ^
 /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /r:System.Windows.Forms.dll /r:System.ServiceProcess.dll /r:System.IO.Compression.FileSystem.dll /r:System.Security.dll %VSTR% "%~dp0app.cs"
if errorlevel 1 ( echo. & echo ОШИБКА сборки & pause & exit /b )
echo Готово: %OUT%
pause