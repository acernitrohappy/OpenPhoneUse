# GOLOS: добавить ваш ключ в GitHub вручную, через браузер Chrome, где вы уже вошли.
# Скрипт по очереди кладёт в буфер обмена имя и значение каждого из 4 секретов; вы вставляете их на странице GitHub.
# В конце буфер очищается. Ключ и пароль никуда, кроме буфера обмена, не передаются.

$ErrorActionPreference = 'Stop'
$Url = 'https://github.com/acernitrohappy/OpenPhoneUse/settings/secrets/actions/new'
$Dir = Join-Path $env:USERPROFILE '.openphoneuse'
$Jks = Join-Path $Dir 'golos-release.jks'
$PassFile = Join-Path $Dir 'ПАРОЛЬ-КЛЮЧА-ГОЛОС.txt'

function Say($t, $c = 'White') { Write-Host $t -ForegroundColor $c }
function Wait($t) { Read-Host $t | Out-Null }

try {
    if (-not (Test-Path $Jks)) { throw "Нет файла ключа: $Jks. Сначала запустите СОЗДАТЬ-КЛЮЧ-ГОЛОС.bat." }
    $Pass = (Get-Content $PassFile -Encoding UTF8 | Where-Object { $_ -match '^Пароль: ' } | Select-Object -First 1) -replace '^Пароль: ', ''
    if (-not $Pass) { throw "В файле $PassFile нет строки «Пароль: ...»." }
    $b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($Jks))

    Say ''
    Say '=== ГОЛОС: ключ в GitHub вручную (4 секрета) ===' Cyan
    Say 'Сейчас откроется страница GitHub в Chrome. Если попросит войти — войдите как обычно.'
    $chrome = @("$env:ProgramFiles\Google\Chrome\Application\chrome.exe", "${env:ProgramFiles(x86)}\Google\Chrome\Application\chrome.exe", "$env:LOCALAPPDATA\Google\Chrome\Application\chrome.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
    if ($chrome) { Start-Process $chrome $Url } else { Start-Process $Url }
    Wait 'Когда страница «New secret» открылась — нажмите Enter здесь'

    $items = @(
        @{ Name = 'RELEASE_KEYSTORE_BASE64'; Value = $b64 },
        @{ Name = 'RELEASE_STORE_PASSWORD'; Value = $Pass },
        @{ Name = 'RELEASE_KEY_ALIAS'; Value = 'golos' },
        @{ Name = 'RELEASE_KEY_PASSWORD'; Value = $Pass }
    )
    $n = 0
    foreach ($it in $items) {
        $n++
        Say ''
        Say "--- Секрет $n из 4: $($it.Name) ---" Yellow
        Set-Clipboard -Value $it.Name
        Wait '1) Имя уже в буфере. Щёлкните поле «Name» на странице, нажмите Ctrl+V. Затем Enter здесь'
        Set-Clipboard -Value $it.Value
        Wait '2) Значение уже в буфере. Щёлкните большое поле «Secret», нажмите Ctrl+V, затем зелёную кнопку «Add secret». Затем Enter здесь'
        if ($n -lt 4) {
            if ($chrome) { Start-Process $chrome $Url } else { Start-Process $Url }
            Wait '3) Открылась новая пустая страница «New secret». Enter здесь'
        }
    }
    Set-Clipboard -Value ' '
    Remove-Variable b64, Pass
    Say ''
    Say 'Готово: 4 секрета добавлены. Буфер обмена очищен.' Green
    Say 'Напишите Claude: «секреты добавлены» — он запустит сборку с вашим ключом.' Green
} catch {
    Say ''
    Say ('ОШИБКА: ' + $_.Exception.Message) -ForegroundColor Red
}
Read-Host 'Enter — закрыть'
