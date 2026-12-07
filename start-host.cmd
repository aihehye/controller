@echo off
setlocal
if "%~1"=="--console" goto console
start "Controller Host" "%ComSpec%" /d /s /c ""%~f0" --console"
exit /b

:console
chcp 65001 >nul
title Controller Host — Live Monitor
echo Tip: Connect your PC and phone to the same network. If discovery misses the host, enter the LAN IPv4 address shown below.
echo(
set "controller_host=%~dp0host\target\release\controller-host.exe"
if not exist "%controller_host%" (
    echo Controller host executable is missing. Run cargo build --release inside the host folder.
    pause
    exit /b 1
)
"%controller_host%"
set "host_exit=%errorlevel%"
if "%host_exit%"=="0" exit /b 0
echo(
echo Controller host exited with code %host_exit%.
pause
exit /b %host_exit%
