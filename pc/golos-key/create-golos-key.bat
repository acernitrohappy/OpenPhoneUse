@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo Zapusk sozdaniya klyucha GOLOS...
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0create-golos-key.ps1"
echo.
echo Okno mozhno zakryt.
pause
