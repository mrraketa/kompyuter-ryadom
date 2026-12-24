@echo off
chcp 866 >nul
set "VSTR="
rem Fajly truby (vps\) edut vnutri exe: master "Svoj server" peredayot ih na server sam
set "FW=C:\Windows\Microsoft.NET\Framework64\v4.0.30319"
set "OUT=%~dp0Телефон на экране.exe"
echo Собираю...
"%FW%\csc.exe" /nologo /target:winexe "/out:%OUT%" "/win32icon:%~dp0app.ico" ^
 "/r:%FW%\WPF\PresentationFramework.dll" "/r:%FW%\WPF\PresentationCore.dll" ^
 "/r:%FW%\WPF\WindowsBase.dll" "/r:%FW%\System.Xaml.dll" ^
 "/resource:%~dp0vps\relay.py,vps.relay.py" "/resource:%~dp0vps\setup.sh,vps.setup.sh" "/resource:%~dp0vps\wizard.sh,vps.wizard.sh" "/resource:%~dp0vps\ryadom-relay.service,vps.ryadom-relay.service" ^
 /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /r:System.Windows.Forms.dll /r:System.ServiceProcess.dll /r:System.IO.Compression.FileSystem.dll /r:System.Security.dll %VSTR% "%~dp0app.cs"
if errorlevel 1 ( echo. & echo ОШИБКА сборки & pause & exit /b )
echo Готово: %OUT%
pause