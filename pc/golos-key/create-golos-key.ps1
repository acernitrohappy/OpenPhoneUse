# GOLOS: создать ваш ключ подписи и передать его GitHub (один раз).
# Запускается двойным щелчком по «СОЗДАТЬ-КЛЮЧ-ГОЛОС.bat». Ключ и пароль остаются только у вас:
# файл ключа — в %USERPROFILE%\.openphoneuse, в GitHub — только в виде секретов репозитория.
# Пароль создаётся случайно этим скриптом; его не видит ни один разработчик и ни один ИИ.

$ErrorActionPreference = 'Stop'
$Log = Join-Path $PSScriptRoot 'журнал-ключа.txt'
try { Start-Transcript -Path $Log -Force | Out-Null } catch {}
trap {
    Write-Host ''
    Write-Host ('ОШИБКА: ' + $_.Exception.Message) -ForegroundColor Red
    Write-Host ('Строка: ' + $_.InvocationInfo.ScriptLineNumber) -ForegroundColor Red
    try { Stop-Transcript | Out-Null } catch {}
    Read-Host 'Сфотографируйте экран или напишите Claude «смотри журнал». Enter — закрыть'
    exit 1
}
$Repo = 'acernitrohappy/OpenPhoneUse'
$Dir = Join-Path $env:USERPROFILE '.openphoneuse'
$Jks = Join-Path $Dir 'golos-release.jks'
$PassFile = Join-Path $Dir 'ПАРОЛЬ-КЛЮЧА-ГОЛОС.txt'
$Alias = 'golos'

function Say($t, $c = 'White') { Write-Host $t -ForegroundColor $c }
function Ask($q) { $a = Read-Host "$q [Д/Н]"; return $a -match '^(д|да|y|yes)$' }
function Refresh-Path {
    $env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [Environment]::GetEnvironmentVariable('Path', 'User')
}

function Find-Keytool {
    $c = @()
    if ($env:JAVA_HOME) { $c += Join-Path $env:JAVA_HOME 'bin\keytool.exe' }
    $c += 'C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe'
    $c += 'C:\Program Files\Android\Android Studio\jre\bin\keytool.exe'
    foreach ($root in 'C:\Program Files\Microsoft', 'C:\Program Files\Eclipse Adoptium', 'C:\Program Files\Java', 'C:\Program Files\Zulu') {
        if (Test-Path $root) { Get-ChildItem $root -Directory -ErrorAction SilentlyContinue | ForEach-Object { $c += Join-Path $_.FullName 'bin\keytool.exe' } }
    }
    foreach ($p in $c) { if (Test-Path $p) { return $p } }
    $cmd = Get-Command keytool.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

function New-Password {
    $chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'.ToCharArray()
    $bytes = New-Object byte[] 28
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return -join ($bytes | ForEach-Object { $chars[$_ % $chars.Length] })
}

Say ''
Say '=== ГОЛОС: ваш ключ подписи ===' Cyan
Say 'Ключ нужен, чтобы новые версии ГОЛОСА ставились поверх старых, без удаления и повторной загрузки модели.'
Say ''

# 1. Ключ: создать или взять уже созданный.
New-Item -ItemType Directory -Force -Path $Dir | Out-Null
if (Test-Path $Jks) {
    Say "Ключ уже есть: $Jks" Yellow
    if (-not (Test-Path $PassFile)) { Say "Нет файла с паролем ($PassFile). Без пароля ключ не передать GitHub. Остановлено." Red; exit 1 }
    $Pass = (Get-Content $PassFile -Encoding UTF8 | Where-Object { $_ -match '^Пароль: ' } | Select-Object -First 1) -replace '^Пароль: ', ''
    if (-not $Pass) { Say 'В файле пароля нет строки «Пароль: ...». Остановлено.' Red; exit 1 }
    Say 'Новый ключ не создаю — старый перезаписывать нельзя.' Yellow
} else {
    $Keytool = Find-Keytool
    if (-not $Keytool) {
        Say 'Не найдена программа keytool (входит в Java).' Yellow
        if (Ask 'Установить Java от Microsoft (Microsoft.OpenJDK.21) через winget?') {
            winget install --id Microsoft.OpenJDK.21 -e --accept-source-agreements --accept-package-agreements
            Refresh-Path
            $Keytool = Find-Keytool
        }
        if (-not $Keytool) { Say 'keytool так и не найден. Остановлено.' Red; exit 1 }
    }
    Say "keytool: $Keytool" DarkGray
    $Pass = New-Password
    $env:GOLOS_KS_PASS = $Pass
    & $Keytool -genkeypair -noprompt -keystore $Jks -storetype PKCS12 -alias $Alias -keyalg RSA -keysize 4096 -validity 10000 `
        -dname 'CN=GOLOS, O=GOLOS owner' -storepass:env GOLOS_KS_PASS -keypass:env GOLOS_KS_PASS | Out-Null
    Remove-Item Env:GOLOS_KS_PASS
    if (-not (Test-Path $Jks)) { Say 'Ключ не создался. Остановлено.' Red; exit 1 }
    @(
        'ГОЛОС — ключ подписи приложения. ХРАНИТЬ. НИКОМУ НЕ ПЕРЕСЫЛАТЬ.',
        "Файл ключа: $Jks",
        "Псевдоним (alias): $Alias",
        "Пароль: $Pass",
        '',
        'Потеря файла ключа или пароля = обновлять ГОЛОС больше нельзя (только удалить и поставить заново).',
        'Сделайте копию файла ключа и этого файла на флешку и в менеджер паролей.'
    ) | Set-Content -Path $PassFile -Encoding UTF8
    @(
        "storeFile=$($Jks -replace '\\','/')",
        "storePassword=$Pass",
        "keyAlias=$Alias",
        "keyPassword=$Pass"
    ) | Set-Content -Path (Join-Path $Dir 'keystore.properties') -Encoding ASCII
    Say "Ключ создан: $Jks" Green
}

# 2. GitHub: четыре секрета репозитория.
Say ''
Say '--- Передать ключ GitHub (секреты репозитория) ---' Cyan
$gh = Get-Command gh.exe -ErrorAction SilentlyContinue
if (-not $gh) {
    Say 'Не найдена программа GitHub CLI (gh).' Yellow
    if (Ask 'Установить GitHub CLI через winget (официальная программа GitHub)?') {
        winget install --id GitHub.cli -e --accept-source-agreements --accept-package-agreements
        Refresh-Path
        $gh = Get-Command gh.exe -ErrorAction SilentlyContinue
    }
}
if (-not $gh) {
    Say 'Без gh секреты нужно добавить вручную по golos/PODPIS.md, шаг 3.' Yellow
} else {
    # gh writes to stderr when not signed in; in Windows PowerShell 5.1 that must not stop the script.
    $ErrorActionPreference = 'Continue'
    $null = & gh auth status -h github.com 2>&1
    $signedIn = ($LASTEXITCODE -eq 0)
    if (-not $signedIn) {
        Say 'Сейчас откроется вход в GitHub в браузере. Войдите сами и разрешите доступ.' Yellow
        & gh auth login -h github.com --web --git-protocol https
    }
    $b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($Jks))
    & gh secret set RELEASE_KEYSTORE_BASE64 -R $Repo --body $b64
    & gh secret set RELEASE_STORE_PASSWORD -R $Repo --body $Pass
    & gh secret set RELEASE_KEY_ALIAS -R $Repo --body $Alias
    & gh secret set RELEASE_KEY_PASSWORD -R $Repo --body $Pass
    if ($LASTEXITCODE -ne 0) { Say 'gh не смог сохранить секреты. Проверьте вход в GitHub и права на репозиторий.' Red; exit 1 }
    Remove-Variable b64
    Say 'Секреты в GitHub добавлены (4 шт.).' Green
    if (Ask 'Собрать ГОЛОС с вашим ключом прямо сейчас?') {
        & gh workflow run golos-build.yml -R $Repo --ref golos-0.4
        Say 'Сборка запущена. Через ~15 минут она будет в Actions → GOLOS build.' Green
    }
}

# 3. Резервная копия.
Say ''
Say '=== ОБЯЗАТЕЛЬНО: резервная копия ===' Red
Say "1. Скопируйте папку $Dir на флешку и храните её дома."
Say '2. Пароль из файла ПАРОЛЬ-КЛЮЧА-ГОЛОС.txt сохраните в менеджер паролей.'
Say '3. Не кладите ключ в облако, почту, мессенджеры и в папку проекта.'
Start-Process explorer.exe $Dir
Say ''
try { Stop-Transcript | Out-Null } catch {}
Read-Host 'Готово. Нажмите Enter, чтобы закрыть'
