@echo off
chcp 866 >nul
rem Проверка закрепления ключа ПК (test\PinCheck.cs) вместе с ryadom.cs: тот же csc из .NET 4,
rem точка входа - PinCheck. Собирается и запускается во временной папке, рядом ничего не
rem остаётся. Код возврата: 0 - всё сошлось, 1 - есть "НЕТ", 2 - не собралось.
setlocal
set "FW=C:\Windows\Microsoft.NET\Framework64\v4.0.30319"
set "OUT=%TEMP%\ryadom-pincheck.exe"
"%FW%\csc.exe" /nologo /target:exe /unsafe /codepage:65001 /define:RYADOM_STEND /main:PinCheck "/out:%OUT%" ^
 "/r:%FW%\WPF\PresentationFramework.dll" "/r:%FW%\WPF\PresentationCore.dll" ^
 "/r:%FW%\WPF\WindowsBase.dll" "/r:%FW%\System.Xaml.dll" ^
 /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /r:System.Security.dll ^
 "%~dp0..\ryadom.cs" "%~dp0VpsTest.cs" "%~dp0PinCheck.cs"
if errorlevel 1 ( echo ОШИБКА сборки проверки & exit /b 2 )
"%OUT%"
set "RC=%errorlevel%"
del "%OUT%" >nul 2>&1
exit /b %RC%
