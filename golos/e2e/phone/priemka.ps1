# GOLOS K33: acceptance of 0.4.x on your own phone, one command in PowerShell (Windows, phone on USB).
#   powershell -ExecutionPolicy Bypass -File golos\e2e\phone\priemka.ps1
#   powershell -ExecutionPolicy Bypass -File golos\e2e\phone\priemka.ps1 -Serial R58M12ABCDE -Only P1,P4
# Finds adb (C:\golos\platform-tools\adb.exe or adb on PATH) and Python 3, then runs run_acceptance.py, which only
# reads the phone through safe_adb.py. Results go to C:\golos\priemka-<date-time> unless -Out is given.
param(
    [string]$Adb = "",
    [string]$Serial = "",
    [string]$Out = "",
    [string]$Only = ""
)
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$env:PYTHONIOENCODING = "utf-8"
$env:PYTHONUTF8 = "1"

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $Adb) {
    if (Test-Path "C:\golos\platform-tools\adb.exe") { $Adb = "C:\golos\platform-tools\adb.exe" }
    elseif (Get-Command adb -ErrorAction SilentlyContinue) { $Adb = (Get-Command adb).Source }
    else {
        Write-Host "Не нашёл adb. Скачайте platform-tools с developer.android.com/tools/releases/platform-tools и распакуйте в C:\golos (PHONE-TEST.md, шаг 1)."
        exit 2
    }
}
$python = $null
foreach ($name in @("python", "py")) {
    if (Get-Command $name -ErrorAction SilentlyContinue) { $python = $name; break }
}
if (-not $python) {
    Write-Host "Не нашёл Python 3. Установите с python.org (отметьте «Add python.exe to PATH»), PHONE-TEST.md, шаг 2."
    exit 2
}
if (-not $Out) { $Out = "C:\golos\priemka-" + (Get-Date -Format "yyyyMMdd-HHmmss") }

$cli = @((Join-Path $here "run_acceptance.py"), "--adb", $Adb, "--out", $Out)
if ($Serial) { $cli += @("--serial", $Serial) }
if ($Only) { $cli += @("--only", $Only) }
Write-Host "adb: $Adb"
Write-Host "Результаты: $Out"
& $python @cli
$code = $LASTEXITCODE
if (Test-Path (Join-Path $Out "PRIEMKA.md")) {
    Write-Host ""
    Write-Host "Итог сохранён: $(Join-Path $Out 'PRIEMKA.md')"
}
exit $code
