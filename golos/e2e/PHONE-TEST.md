# ГОЛОС: испытания на своём телефоне (Windows, USB)

Для кого: владелец, Windows-ноутбук, опыт Android-разработки не нужен.
Что даёт: те же сценарии, что гоняются на эмуляторе в GitHub Actions (`golos/e2e/flows`), но на настоящем телефоне,
плюс снимки экранов WhatsApp, Telegram и Gmail для будущих адаптеров мессенджеров.
Время: первый раз около 40 минут (установка), дальше 10 минут.

> **Внимание.** Каждый сценарий начинается со сброса данных приложения ГОЛОС (`clearState`): стираются его чаты,
> настройки и **скачанные модели** (Gemma — 2,6 ГБ). Остальной телефон не трогается.
> Поэтому гоняйте сценарии на свежей установке ГОЛОС, **до** загрузки моделей, — или будьте готовы скачать их заново.
> Сценарии ничего не отправляют: загрузка модели в них отменяется, «облачный» поставщик — несуществующий сервер на
> самом телефоне (`localhost`), задача получает отказ до любого сетевого запроса.

## 0. Что нужно

- Телефон на Android 11 или новее, **язык системы — русский** (сценарии ищут русские надписи).
- USB-кабель **с передачей данных** (кабель «только для зарядки» не подойдёт).
- Папка `C:\golos` — всё кладём туда (путь без русских букв и пробелов: так надёжнее).
- Артефакт последнего прогона эмулятора: GitHub → `acernitrohappy/OpenPhoneUse` → Actions → **GOLOS emulator** →
  последний прогон → Artifacts → `GOLOS-e2e-<номер>`. Распакуйте в `C:\golos\e2e`. Внутри — папка `golos\e2e`
  со сценариями (и отчёты эмулятора для сравнения).
- APK ГОЛОС: Actions → **GOLOS build** → прогон → `GOLOS-debug-<номер>` → `GOLOS-debug.apk` в `C:\golos`.

## 1. ADB (platform-tools) — только с официального сайта Google

1. Откройте https://developer.android.com/tools/releases/platform-tools → **Download SDK Platform-Tools for Windows**,
   примите условия. Другие сайты и «сборки adb» не используйте.
2. Распакуйте архив в `C:\golos` — получится `C:\golos\platform-tools\adb.exe`.
3. Откройте **PowerShell** (Пуск → PowerShell) и проверьте:
   ```powershell
   cd C:\golos\platform-tools
   .\adb.exe version
   ```
   Должна появиться строка `Android Debug Bridge version ...`.

## 2. Отладка по USB на телефоне

1. Настройки → «О телефоне» (Samsung: «Сведения о телефоне» → «Сведения о ПО») → 7 раз нажмите **«Номер сборки»**
   (Xiaomi: «Версия MIUI/HyperOS»). Появится «Вы стали разработчиком».
2. Настройки → «Система» → **«Для разработчиков»** (Samsung: в конце списка настроек) → включите **«Отладка по USB»**.
   Xiaomi: ещё **«Установка через USB»** и **«Отладка по USB (настройки безопасности)»** — без них сценарии не нажимают кнопки.
3. На время испытаний: «Для разработчиков» → «Не выключать экран» (или тайм-аут экрана 10 минут). Экран должен быть
   разблокирован и включён, пока идут сценарии.
4. Подключите кабель и выполните:
   ```powershell
   .\adb.exe devices
   ```
   На телефоне появится «Разрешить отладку по USB?» → **Разрешить**. Повторите команду: должно быть
   `XXXXXXXX    device`. Если `unauthorized` — снова посмотрите на экран телефона; если пусто — другой кабель или порт.

## 3. Установить ГОЛОС

Сначала сверьте файл (значение — в прогоне `GOLOS build`, файл `GOLOS-debug.apk.sha256`):
```powershell
certutil -hashfile C:\golos\GOLOS-debug.apk SHA256
```
Если ГОЛОС уже стоит из другой сборки, установка может отказать из-за другой подписи (у каждой сборки Actions свой
отладочный ключ) — тогда сначала удалите старую: `.\adb.exe uninstall com.phoneuse`.
```powershell
.\adb.exe install -r C:\golos\GOLOS-debug.apk
```
Ответ `Success` — готово.

## 4. Java 17 и Maestro (тот же, что на эмуляторе)

1. **Java**: https://adoptium.net → Temurin **17 (LTS)** → Windows x64 **.msi**. При установке включите
   «Set JAVA_HOME variable». Проверка в новом окне PowerShell: `java -version` → `17...`.
2. **Maestro** 2.13.0 (Apache 2.0, mobile-dev-inc/Maestro): скачайте
   https://github.com/mobile-dev-inc/maestro/releases/download/cli-2.13.0/maestro.zip в `C:\golos` и сверьте:
   ```powershell
   certutil -hashfile C:\golos\maestro.zip SHA256
   ```
   Должно быть `ccc536679ed35e3a84b7e9e5c364f2371204c291fb331fec8c00e3e496dda5ff`. Не совпало — не распаковывайте.
   Совпало — распакуйте в `C:\golos` (получится `C:\golos\maestro\bin\maestro.bat`).

## 5. Запуск сценариев

Каждый раз в новом окне PowerShell:
```powershell
cd C:\golos\e2e
$env:Path = "C:\golos\platform-tools;C:\golos\maestro\bin;" + $env:Path
# Без отчётов о пользовании и без проверки обновлений Maestro:
$env:MAESTRO_CLI_NO_ANALYTICS = "1"
$env:MAESTRO_DISABLE_UPDATE_CHECK = "true"
$env:MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED = "true"
adb devices
maestro test golos\e2e\flows --format junit --output C:\golos\otchet-telefon.xml --test-output-dir C:\golos\rezultat
```
- Первый запуск ставит на телефон два служебных приложения Maestro (`dev.mobile.maestro`, `dev.mobile.maestro.test`) —
  через них сценарий нажимает кнопки. Xiaomi/Samsung могут спросить разрешение на установку — разрешите.
- Во время прогона не трогайте телефон. Экраны и результаты — в `C:\golos\rezultat`, итог — в конце вывода
  (сколько сценариев прошло и какие упали) и в `C:\golos\otchet-telefon.xml`.
- Один сценарий отдельно: `maestro test golos\e2e\flows\03-model-manager.yaml`.

Что проверяют сценарии:

| Файл | Что проверяет |
|---|---|
| `01-first-launch.yaml` | приложение открывается, главный экран и список разговоров на русском |
| `02-settings-defaults.yaml` | облако выключено, голосовое подтверждение включено, «Только локальный голос» есть и выключен; открываются «Локальная модель (на телефоне)» и менеджер моделей |
| `03-model-manager.yaml` | Gemma 4 E2B/E4B, Vosk, T-one, Supertonic с размерами; у Supertonic перед загрузкой — лицензия OpenRAIL-M; загрузка отменяется |
| `04-cloud-refusal.yaml` | облачный поставщик при выключенном облаке → отказ с текстом про приватность |

**Разрешения** (то же, что проверяет эмулятор): пустой ответ — хорошо.
```powershell
adb shell dumpsys package com.phoneuse | findstr /C:"ACCESS_BACKGROUND_LOCATION" /C:"SET_WALLPAPER" /C:"READ_MEDIA_IMAGES"
```

**Доступность экрана** (по желанию, нужен Python с https://python.org): откройте нужный экран ГОЛОС, затем
```powershell
adb shell uiautomator dump /sdcard/golos-screen.xml
adb pull /sdcard/golos-screen.xml C:\golos\golos-screen.xml
python golos\e2e\check_a11y.py C:\golos\golos-screen.xml
```

После испытаний: служебные приложения Maestro можно удалить —
`adb uninstall dev.mobile.maestro` и `adb uninstall dev.mobile.maestro.test`; отладку по USB — выключить.
Потом скачайте модели в ГОЛОС, как в `golos/RELIZ-0.2.md`.

## 6. Снимки экранов WhatsApp, Telegram, Gmail (для адаптеров мессенджеров)

> **Важно: в снимке видно всё, что на экране, текстом** — имена, номера, адреса, текст переписки и писем.
> Снимайте **только тестовые чаты**: WhatsApp — «Чат с самим собой» (написать себе) или тестовый контакт;
> Telegram — «Избранное»; Gmail — тестовый ящик или папка без личных писем. Перед отправкой откройте файл `.xml`
> в Блокноте и проверьте, что лишнего нет. Не выкладывайте снимки в GitHub; передайте архитектору лично.

Снимок одного экрана (имя файла меняйте под экран):
```powershell
mkdir C:\golos\dumps -Force
adb shell uiautomator dump /sdcard/whatsapp-chat.xml
adb pull /sdcard/whatsapp-chat.xml C:\golos\dumps\
adb shell screencap -p /sdcard/whatsapp-chat.png
adb pull /sdcard/whatsapp-chat.png C:\golos\dumps\
adb shell rm /sdcard/whatsapp-chat.xml /sdcard/whatsapp-chat.png
```
(Картинку снимаем через файл на телефоне: в PowerShell перенаправление `>` портит PNG.)
Если ответ `ERROR: could not get idle state` — подождите, пока на экране ничего не двигается, и повторите.
Если запущен сценарий Maestro — дождитесь его конца (они мешают друг другу).

Какие экраны нужны (по одному снимку на строку):

| Приложение | Экран | Имя файла |
|---|---|---|
| WhatsApp | список чатов | `whatsapp-list` |
| WhatsApp | тестовый чат, в поле набран текст (не отправлять), видна кнопка отправки | `whatsapp-chat` |
| WhatsApp | тестовый чат, открыто меню вложений (скрепка) | `whatsapp-attach` |
| Telegram | список чатов | `telegram-list` |
| Telegram | «Избранное», в поле набран текст (не отправлять) | `telegram-chat` |
| Gmail | входящие (тестовый ящик) | `gmail-inbox` |
| Gmail | открытое письмо | `gmail-letter` |
| Gmail | новое письмо: заполнены «Кому» (свой адрес), тема и текст, не отправлять | `gmail-compose` |

Набранный текст после снимка сотрите — ничего не отправляйте. Если какой-то экран снимается чёрным (защита
приложения), `.xml` всё равно нужен: он не зависит от картинки.

## 7. Что сообщить архитектору

- `C:\golos\otchet-telefon.xml` и папку `C:\golos\rezultat` (архивом);
- модель телефона и версию Android (Настройки → «О телефоне»);
- вывод проверки разрешений;
- папку `C:\golos\dumps` (после своей проверки на личные данные).
