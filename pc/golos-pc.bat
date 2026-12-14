@echo off
rem GOLOS K37: "Lucirion Voice PC" (formerly GOLOS PC) - double-click to install, then to start the bridge (the desktop shortcut runs this too).
rem   golos-pc.bat            install the first time, start the bridge after that
rem   golos-pc.bat install    install again          golos-pc.bat new-code    a new pairing code
rem   golos-pc.bat qr         the pairing QR code for the phone (in this window and in the browser)
chcp 65001 >nul
title Lucirion Voice PC
set "PS1=%~dp0install-golos-pc.ps1"
if not exist "%PS1%" (
  echo install-golos-pc.ps1 not found next to golos-pc.bat
  pause
  exit /b 1
)
set "MODE="
if /i "%~1"=="install" set "MODE=-Install"
if /i "%~1"=="new-code" set "MODE=-NewCode"
if /i "%~1"=="run" set "MODE=-Run"
if /i "%~1"=="qr" set "MODE=-Qr"
powershell -NoProfile -ExecutionPolicy Bypass -File "%PS1%" %MODE%
if errorlevel 1 pause
