@echo off
rem GOLOS: create your signing key and give it to GitHub (once). Double-click this file.
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0create-golos-key.ps1"
