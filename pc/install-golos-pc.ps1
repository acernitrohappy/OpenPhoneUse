# GOLOS K37: "Lucirion Voice PC" (ранее «ГОЛОС ПК») — установка и запуск мозга Lucirion Voice на компьютере владельца
# (Windows 10/11). K87: новое имя только в том, что видно человеку; пути GOLOS-PC, имена файлов и правило
# брандмауэра прежние — на них завязана уже установленная система.
#
# Двойной щелчок по golos-pc.bat запускает этот файл. Что он делает:
#   1. Проверяет Ollama. Если нет — открывает официальную страницу ollama.com/download и останавливается
#      (сам исполняемые файлы не скачивает).
#   2. Проверяет Python 3.9+ (нужен мосту golos-bridge). Если нет — подсказывает официальную установку
#      (python.org или winget от Microsoft, только с вашего согласия).
#   3. Ollama слушает только этот компьютер (OLLAMA_HOST=127.0.0.1:11434): по Wi-Fi её не видно.
#   4. Скачивает модель через "ollama pull" (по умолчанию qwen3:8b — под видеокарту с 8 ГБ, с вызовом инструментов).
#   5. Ставит мост golos-bridge в %LOCALAPPDATA%\GOLOS-PC: HTTPS, код спаривания, только домашняя сеть.
#      Код и ключ сертификата — в %APPDATA%\GOLOS-PC (ваш профиль), не в репозитории.
#   6. Правило брандмауэра: вход на порт моста только из ЧАСТНОЙ сети (спросит права администратора один раз).
#   7. Ярлык "Lucirion Voice PC" на рабочем столе (старый ярлык "ГОЛОС ПК" убирается) со своей иконкой; показывает адрес и код для телефона.
#
#   powershell -ExecutionPolicy Bypass -File install-golos-pc.ps1            установка (или запуск, если уже установлено)
#   ... -Run           запустить мост и показать код            ... -Install   установить заново
#   ... -NewCode       новый код спаривания (телефон нужно спарить снова)
#   ... -Qr            QR-код для телефона: в окне и страницей в браузере (%APPDATA%\GOLOS-PC\pair.html, удаляется сама)
#   ... -Model qwen2.5:7b   выбрать модель без вопроса          ... -Unattended   без вопросов (значения по умолчанию)
#   Для проверки установщика без Ollama и без сети (CI): -SkipOllama -NoPull -NoFirewall
[CmdletBinding()]
param(
    [switch]$Run,
    [switch]$Install,
    [switch]$NewCode,
    [switch]$Qr,
    [string]$Model = "",
    [int]$Port = 11500,
    [switch]$Unattended,
    [switch]$SkipOllama,
    [switch]$NoPull,
    [switch]$NoFirewall
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

$AppDir = Join-Path $env:LOCALAPPDATA "GOLOS-PC"
$ConfigDir = Join-Path $env:APPDATA "GOLOS-PC"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$RuleName = "GOLOS PC bridge (private network only)"

# Модели 7–9B с поддержкой инструментов в библиотеке Ollama; по размеру помещаются в 8 ГБ видеопамяти с контекстом 12k.
$Models = @(
    @{ Name = "qwen3:8b";    Size = "5.2 ГБ"; Note = "рекомендуется: лучший выбор инструментов среди 7–9B, хороший русский" },
    @{ Name = "qwen2.5:7b";  Size = "4.7 ГБ"; Note = "быстрее, без «размышлений»; слабее в выборе инструментов" },
    @{ Name = "llama3.1:8b"; Size = "4.9 ГБ"; Note = "запасной вариант; по-русски слабее" },
    @{ Name = "qwen3:14b";   Size = "9.3 ГБ"; Note = "умнее, но нужна видеокарта 12 ГБ+; на 8 ГБ будет медленно" }
)

function Say([string]$text, [string]$color = "Gray") { Write-Host $text -ForegroundColor $color }
function Step([string]$text) { Write-Host ""; Write-Host "== $text" -ForegroundColor Cyan }
function Fail([string]$text) {
    Write-Host ""
    Write-Host $text -ForegroundColor Red
    if (-not $Unattended) { Read-Host "Нажмите Enter, чтобы закрыть" | Out-Null }
    exit 1
}
function Ask([string]$question) {
    if ($Unattended) { return $false }
    $a = Read-Host "$question [Д/Н]"
    return $a -match '^(д|да|y|yes)$'
}

function Find-Ollama {
    $cmd = Get-Command ollama -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $p = Join-Path $env:LOCALAPPDATA "Programs\Ollama\ollama.exe"
    if (Test-Path $p) { return $p }
    # Ollama, поставленная на другой диск (например D:\ollama).
    foreach ($d in (Get-PSDrive -PSProvider FileSystem -ErrorAction SilentlyContinue)) {
        foreach ($rel in @("ollama\ollama.exe", "Ollama\ollama.exe", "Program Files\Ollama\ollama.exe", "Programs\Ollama\ollama.exe")) {
            $c = Join-Path $d.Root $rel
            if (Test-Path $c) { return $c }
        }
    }
    return $null
}

# Python 3.9+; не берём заглушку Microsoft Store из WindowsApps (она открывает магазин вместо запуска).
function Find-Python {
    $candidates = @()
    $py = Get-Command py -ErrorAction SilentlyContinue
    if ($py) {
        try {
            $exe = (& $py.Source -3 -c "import sys; print(sys.executable)" 2>$null | Select-Object -First 1)
            if ($exe) { $candidates += $exe.Trim() }
        } catch { }
    }
    foreach ($name in @("python", "python3")) {
        Get-Command $name -All -ErrorAction SilentlyContinue | ForEach-Object {
            if ($_.Source -notmatch "WindowsApps") { $candidates += $_.Source }
        }
    }
    foreach ($c in $candidates) {
        try {
            $ok = (& $c -c "import sys; print(1 if sys.version_info >= (3, 9) else 0)" 2>$null | Select-Object -First 1)
            if ("$ok".Trim() -eq "1") { return $c }
        } catch { }
    }
    return $null
}

function Lan-Addresses {
    try {
        Get-NetIPAddress -AddressFamily IPv4 -ErrorAction Stop |
            Where-Object { $_.IPAddress -match '^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)' } |
            Select-Object -ExpandProperty IPAddress
    } catch { @() }
}

function Test-Port([string]$ip, [int]$p) {
    $c = New-Object System.Net.Sockets.TcpClient
    try {
        $r = $c.BeginConnect($ip, $p, $null, $null)
        if ($r.AsyncWaitHandle.WaitOne(1500)) { $c.EndConnect($r); return $true }
        return $false
    } catch { return $false } finally { $c.Close() }
}

function Bridge([string[]]$arguments) {
    $env:PYTHONIOENCODING = "utf-8"
    $env:PYTHONUTF8 = "1"
    try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch {}
    $python = (Get-Content (Join-Path $AppDir "python.txt") -ErrorAction Stop | Select-Object -First 1).Trim()
    # Out-Host: the bridge's lines go to the window, only the exit code is the function's result.
    & $python (Join-Path $AppDir "golos_bridge.py") --config-dir $ConfigDir @arguments | Out-Host
    return $LASTEXITCODE
}

function Installed { return (Test-Path (Join-Path $AppDir "installed.txt")) -and (Test-Path (Join-Path $AppDir "python.txt")) }

function Start-Bridge {
    $Host.UI.RawUI.WindowTitle = "Lucirion Voice PC"
    $o = Find-Ollama
    if ($o -and -not (Test-Port "127.0.0.1" 11434)) {
        Say "Запускаю Ollama…"
        $tray = Join-Path (Split-Path -Parent $o) "ollama app.exe"
        if (Test-Path $tray) { Start-Process $tray } else { Start-Process $o -ArgumentList "serve" -WindowStyle Hidden }
        for ($i = 0; $i -lt 20 -and -not (Test-Port "127.0.0.1" 11434); $i++) { Start-Sleep -Milliseconds 500 }
    }
    foreach ($ip in Lan-Addresses) {
        if (Test-Port $ip 11434) {
            Say "ВНИМАНИЕ: Ollama видна в сети по адресу ${ip}:11434 (без пароля). Закройте Ollama в трее и запустите Lucirion Voice PC снова." "Yellow"
        }
    }
    $rc = Bridge @("serve")
    if ($rc -ne 0) { Fail "Мост golos-bridge остановился с ошибкой ($rc)." }
}

# ---------------------------------------------------------------------------------------------------------------
if ($NewCode) {
    if (-not (Installed)) { Fail "Lucirion Voice PC ещё не установлен: запустите golos-pc.bat." }
    $null = Bridge @("new-code")
    if (-not $Unattended) { Read-Host "Нажмите Enter, чтобы закрыть" | Out-Null }
    exit 0
}
if ($Qr) {
    # GOLOS K79: телефон сканирует QR — переписывать адрес и код не нужно.
    if (-not (Installed)) { Fail "Lucirion Voice PC ещё не установлен: запустите golos-pc.bat." }
    $null = Bridge @("qr")
    if (-not $Unattended) { Read-Host "Нажмите Enter, чтобы закрыть" | Out-Null }
    exit 0
}
if ($Run -or ((Installed) -and -not $Install)) {
    if (-not (Installed)) { Fail "Lucirion Voice PC ещё не установлен: запустите golos-pc.bat." }
    Start-Bridge
    exit 0
}

Say "Lucirion Voice PC — установка. Ничего не отправляется в интернет, кроме скачивания модели из библиотеки Ollama." "Green"

# 1. Ollama ------------------------------------------------------------------------------------------------------
Step "1/7 Ollama"
$ollama = Find-Ollama
if (-not $ollama -and -not $SkipOllama) {
    Say "Ollama не найдена. Установите её с официального сайта: https://ollama.com/download/windows" "Yellow"
    Say "Скачайте OllamaSetup.exe, установите, затем снова дважды щёлкните golos-pc.bat."
    if (Ask "Открыть страницу загрузки Ollama в браузере?") { Start-Process "https://ollama.com/download/windows" }
    Fail "Установка остановлена: нужна Ollama."
}
if ($ollama) { Say "Найдена: $ollama" } else { Say "Пропущено (-SkipOllama)." }

# 2. Python ------------------------------------------------------------------------------------------------------
Step "2/7 Python для моста"
$python = Find-Python
if (-not $python) {
    Say "Python 3.9+ не найден. Официальная установка: https://www.python.org/downloads/windows/" "Yellow"
    $winget = Get-Command winget -ErrorAction SilentlyContinue
    if ($winget -and (Ask "Установить Python 3.12 через winget (официальный менеджер Microsoft)?")) {
        & $winget.Source install --exact --id Python.Python.3.12 --scope user --accept-package-agreements --source winget
        $env:Path = [Environment]::GetEnvironmentVariable("Path", "User") + ";" + [Environment]::GetEnvironmentVariable("Path", "Machine")
        $python = Find-Python
    } elseif (Ask "Открыть страницу загрузки Python?") {
        Start-Process "https://www.python.org/downloads/windows/"
    }
    if (-not $python) { Fail "Установите Python (галочка «Add python.exe to PATH»), затем снова запустите golos-pc.bat." }
}
Say "Найден: $python"

# 3. Ollama только на этом компьютере ----------------------------------------------------------------------------
Step "3/7 Ollama слушает только этот компьютер"
$old = [Environment]::GetEnvironmentVariable("OLLAMA_HOST", "User")
if ($old -and $old -notmatch '^(127\.0\.0\.1|localhost)(:|$)') {
    Say "Было OLLAMA_HOST=$old (Ollama открыта в сети без пароля) — меняю на 127.0.0.1:11434." "Yellow"
}
$envs = [ordered]@{
    "OLLAMA_HOST" = "127.0.0.1:11434"
    # Контекст 12k токенов: компактная инструкция ГОЛОСА (~2 тыс.) + экраны и шаги длинной задачи; с flash attention
    # и 8-битным кэшем модель 8B и кэш вместе помещаются в 8 ГБ видеопамяти.
    "OLLAMA_CONTEXT_LENGTH" = "12288"
    "OLLAMA_FLASH_ATTENTION" = "1"
    "OLLAMA_KV_CACHE_TYPE" = "q8_0"
}
foreach ($k in $envs.Keys) {
    [Environment]::SetEnvironmentVariable($k, $envs[$k], "User")
    Set-Item -Path "Env:$k" -Value $envs[$k]
}
$machineHost = [Environment]::GetEnvironmentVariable("OLLAMA_HOST", "Machine")
if ($machineHost -and $machineHost -notmatch '^(127\.0\.0\.1|localhost)') {
    Say "ВНИМАНИЕ: в системных переменных OLLAMA_HOST=$machineHost. Уберите её (Параметры → Система → О системе → Дополнительные параметры → Переменные среды)." "Yellow"
}
# Где лежат уже скачанные модели: Ollama после перезапуска должна смотреть туда же, иначе список пустой.
function Count-Manifests($dir) {
    $m = Join-Path $dir "manifests"
    if (-not (Test-Path $m)) { return 0 }
    return @(Get-ChildItem $m -Recurse -File -ErrorAction SilentlyContinue).Count
}
function Find-ModelsDir {
    $set = [Environment]::GetEnvironmentVariable("OLLAMA_MODELS", "User")
    if (-not $set) { $set = [Environment]::GetEnvironmentVariable("OLLAMA_MODELS", "Machine") }
    if ($set -and (Count-Manifests $set) -gt 0) { return $set }
    $cands = @()
    if ($set) { $cands += $set }
    $cands += (Join-Path $env:USERPROFILE ".ollama\models"); $cands += $env:USERPROFILE
    if ($ollama) { $od = Split-Path -Parent $ollama; $cands += (Join-Path $od "models"); $cands += (Join-Path $od ".ollama\models") }
    foreach ($d in (Get-PSDrive -PSProvider FileSystem -ErrorAction SilentlyContinue)) {
        $r = $d.Root
        $cands += (Join-Path $r "ollama\models"); $cands += (Join-Path $r "Ollama\models"); $cands += (Join-Path $r "models")
        $cands += (Join-Path $r ".ollama\models"); $cands += (Join-Path $r "AI\ollama\models")
    }
    $best = $null; $bestN = 0
    foreach ($c in ($cands | Select-Object -Unique)) {
        $n = Count-Manifests $c
        if ($n -gt $bestN) { $best = $c; $bestN = $n }
    }
    return $best
}
$modelsDir = Find-ModelsDir
if ($modelsDir) {
    $cur = [Environment]::GetEnvironmentVariable("OLLAMA_MODELS", "User")
    if ($cur -ne $modelsDir) {
        Say "Нашёл скачанные модели: $modelsDir — Ollama будет брать их оттуда (OLLAMA_MODELS)." "Yellow"
        [Environment]::SetEnvironmentVariable("OLLAMA_MODELS", $modelsDir, "User")
    }
    Set-Item -Path "Env:OLLAMA_MODELS" -Value $modelsDir
    # GOLOS: Ollama по умолчанию держит 4096 токенов, экран телефона с инструкцией не влезает и модель теряет задачу.
    foreach ($kv in @(@("OLLAMA_CONTEXT_LENGTH", "16384"), @("OLLAMA_FLASH_ATTENTION", "1"), @("OLLAMA_KV_CACHE_TYPE", "q8_0"))) {
        if (-not [Environment]::GetEnvironmentVariable($kv[0], "User")) { [Environment]::SetEnvironmentVariable($kv[0], $kv[1], "User") }
        Set-Item -Path ("Env:" + $kv[0]) -Value ([Environment]::GetEnvironmentVariable($kv[0], "User"))
    }
} else {
    Say "Скачанных моделей Ollama не нашёл. Если модель — файл .gguf (например из LM Studio), её можно добавить командой: ollama create имя -f Modelfile (в Modelfile строка FROM путь\к\файлу.gguf)." "Yellow"
}
if ($ollama) {
    # Ollama читает переменные при запуске: перезапускаем её.
    Get-Process -Name "ollama app", "ollama" -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Seconds 1
    $tray = Join-Path (Split-Path -Parent $ollama) "ollama app.exe"
    if (Test-Path $tray) { Start-Process $tray } else { Start-Process $ollama -ArgumentList "serve" -WindowStyle Hidden }
    for ($i = 0; $i -lt 30 -and -not (Test-Port "127.0.0.1" 11434); $i++) { Start-Sleep -Milliseconds 500 }
    if (-not (Test-Port "127.0.0.1" 11434)) { Fail "Ollama не запустилась. Запустите её из меню Пуск и повторите." }
    foreach ($ip in Lan-Addresses) {
        if (Test-Port $ip 11434) { Say "ВНИМАНИЕ: Ollama всё ещё видна по ${ip}:11434. Перезагрузите компьютер и запустите Lucirion Voice PC." "Yellow" }
    }
    Say "Готово: Ollama отвечает только на 127.0.0.1:11434."
}

# 4. Модель ------------------------------------------------------------------------------------------------------
Step "4/7 Модель"
if (-not $Model) {
    $Model = $Models[0].Name
    if (-not $Unattended) {
        Say "Выберите модель (под видеокарту RTX 4060, 8 ГБ):"
        for ($i = 0; $i -lt $Models.Count; $i++) { Say ("  {0}) {1,-12} {2,-7} {3}" -f ($i + 1), $Models[$i].Name, $Models[$i].Size, $Models[$i].Note) }
        if ($ollama) {
            Say "Уже скачаны на этом компьютере:"
            & $ollama list 2>$null | ForEach-Object { Say "  $_" }
        }
        $n = Read-Host "Номер или имя уже скачанной модели, например qwen3:8b (Enter = 1)"
        if ($n -match '^[1-9]$' -and [int]$n -le $Models.Count) { $Model = $Models[[int]$n - 1].Name }
        elseif ($n -match '^[A-Za-z0-9._:/-]+$') { $Model = $n }
    }
}
if ($Model -notmatch '^[A-Za-z0-9._:/-]+$') { Fail "Странное имя модели: $Model" }
Say "Модель: $Model"
if ($NoPull -or -not $ollama) {
    Say "Скачивание пропущено (-NoPull)."
} else {
    Say "Скачиваю через «ollama pull $Model» (несколько ГБ, один раз)…"
    & $ollama pull $Model
    if ($LASTEXITCODE -ne 0) { Fail "Модель не скачалась. Проверьте интернет и запустите golos-pc.bat снова." }
}

# 5. Мост --------------------------------------------------------------------------------------------------------
Step "5/7 Мост golos-bridge"
New-Item -ItemType Directory -Force -Path $AppDir | Out-Null
if ((Resolve-Path $Here).Path.TrimEnd("\") -ne (Resolve-Path $AppDir).Path.TrimEnd("\")) {
    foreach ($f in @("golos-bridge\golos_bridge.py", "golos-pc.ico", "install-golos-pc.ps1", "golos-pc.bat", "README.md")) {
        $src = Join-Path $Here $f
        if (Test-Path $src) { Copy-Item -Force $src (Join-Path $AppDir (Split-Path -Leaf $f)) }
    }
}
if (-not (Test-Path (Join-Path $AppDir "golos_bridge.py"))) { Fail "Не найден golos-bridge\golos_bridge.py рядом с установщиком." }
Set-Content -Path (Join-Path $AppDir "python.txt") -Value $python -Encoding UTF8
$rc = Bridge @("init", "--model", $Model, "--port", "$Port")
if ($rc -ne 0) { Fail "Мост не настроился ($rc)." }
Say "Код спаривания и сертификат: $ConfigDir (только в вашем профиле)."

# 6. Брандмауэр --------------------------------------------------------------------------------------------------
Step "6/7 Брандмауэр: только частная сеть"
if ($NoFirewall) {
    Say "Пропущено (-NoFirewall)."
} else {
    $fw = "Remove-NetFirewallRule -DisplayName '$RuleName' -ErrorAction SilentlyContinue; " +
          "New-NetFirewallRule -DisplayName '$RuleName' -Direction Inbound -Action Allow -Protocol TCP -LocalPort $Port " +
          "-Profile Private -Program '$python' | Out-Null"
    Say "Нужны права администратора, чтобы открыть порт $Port для частной (домашней) сети. Windows спросит разрешение."
    try {
        $p = Start-Process powershell -Verb RunAs -Wait -PassThru -WindowStyle Hidden -ArgumentList @("-NoProfile", "-Command", $fw)
        if ($p.ExitCode -eq 0) { Say "Правило «$RuleName» создано: вход на порт $Port только из частной сети." }
        else { Say "Правило не создано (код $($p.ExitCode))." "Yellow" }
    } catch {
        Say "Правило не создано: права администратора не получены. Телефон может не достучаться до компьютера." "Yellow"
    }
    try {
        $public = Get-NetConnectionProfile -ErrorAction Stop | Where-Object { $_.NetworkCategory -eq "Public" }
        foreach ($n in $public) {
            Say "Сеть «$($n.Name)» отмечена как ОБЩЕСТВЕННАЯ: в ней мост закрыт." "Yellow"
            if (Ask "Это ваша домашняя сеть? Сделать её частной?") {
                Start-Process powershell -Verb RunAs -Wait -WindowStyle Hidden -ArgumentList @("-NoProfile", "-Command",
                    "Set-NetConnectionProfile -InterfaceIndex $($n.InterfaceIndex) -NetworkCategory Private")
            }
        }
    } catch { }
    Say "Если Windows сама спросит про доступ python.exe к сети — отметьте только «Частные сети»."
}

# 7. Ярлык -------------------------------------------------------------------------------------------------------
Step "7/7 Ярлык «Lucirion Voice PC» на рабочем столе"
$desktop = [Environment]::GetFolderPath("Desktop")
if (-not $desktop) { $desktop = Join-Path $env:USERPROFILE "Desktop" }
New-Item -ItemType Directory -Force -Path $desktop | Out-Null
$lnk = Join-Path $desktop "Lucirion Voice PC.lnk"
# WScript.Shell saves only to a path in the system code page: an ASCII name first, then renamed (Unicode-safe).
$tmp = Join-Path $desktop "golos-pc-shortcut.lnk"
$shell = New-Object -ComObject WScript.Shell
$s = $shell.CreateShortcut($tmp)
$s.TargetPath = Join-Path $AppDir "golos-pc.bat"
$s.WorkingDirectory = $AppDir
$s.IconLocation = (Join-Path $AppDir "golos-pc.ico") + ",0"
$s.Description = "Lucirion Voice PC: the Lucirion Voice brain on this computer"
$s.Save()
if (Test-Path -LiteralPath $lnk) { Remove-Item -LiteralPath $lnk -Force }
Move-Item -LiteralPath $tmp -Destination $lnk -Force
# K87: the desktop shortcut of the former name, made by an earlier install of this script, goes.
$oldLnk = Join-Path $desktop "ГОЛОС ПК.lnk"
if (Test-Path -LiteralPath $oldLnk) { Remove-Item -LiteralPath $oldLnk -Force -ErrorAction SilentlyContinue }
Set-Content -Path (Join-Path $AppDir "installed.txt") -Value ("{0} {1}" -f (Get-Date -Format s), $Model) -Encoding UTF8
Say "Ярлык: $lnk"

Say ""
Say "Установка закончена. Дальше на телефоне: Lucirion Voice → Настройки → AI → «Мой компьютер» → «Сканировать QR»." "Green"
if ($Unattended) {
    $null = Bridge @("show")
    exit 0
}
# GOLOS K79: QR-код в браузере — телефон сканирует его, код не переписывается.
if (Ask "Открыть QR-код для телефона в браузере?") { $null = Bridge @("qr", "--no-console") }
Say "Позже QR-код можно открыть снова: golos-pc.bat qr. Никому его не показывайте." "Yellow"
Start-Bridge
