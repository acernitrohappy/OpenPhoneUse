# Отчёт K26 — банковские и платёжные приложения исключены из автоматизации

Ветка `golos/k26-banki` (от `golos-0.3`). Код проверен прогоном GitHub Actions №79 (run 46979826031, коммит f375394): **success**, модульные тесты: 1956 всего, 0 упало, 1 пропущен (238 классов), debug APK собран. Прогон №77 (2802a84) упал на одном моём тесте (ошибка в самом тесте, см. п. 3), исправлено.

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| Список и эвристика | `risk/BankAppPolicy.kt`: `KNOWN_PACKAGES` (РФ, Украина, Колумбия, Испания, международные, крипто, корейские из исходного RiskGuard), слова-бренды в метке (`KNOWN_LABEL_WORDS`), эвристика `looksLikeBank` (bank/банк/кошел/wallet/гаманець/billetera/monedero; начало слова с banc; pay в начале или конце слова, кроме display/replay и т.п.). `isBlocked(packageName, label)`, решатель `allows(tool, key, packageName, label)` | `BankAppPolicyTest.knownBankPackagesAreBlocked`, `labelOrPackageThatReadsAsABankIsBlocked`, `ordinaryAppsAreNotBlocked` (WhatsApp, Telegram, Chrome, YouTube, Play, Settings, Display…), `deciderRefusesEveryScreenToolInABankAndAllowsOpening` — прогон №79 зелёный |
| Встраивание | `agent/ToolExecutor.kt`: `refuseBank()` перед каждым действием и `isBankScreen()` в `privateScreen()` перед выдачей экрана модели. Действие не выполняется, модель получает «BANK APP: <строка для пользователя>…» и пустой экран без элементов, текста и картинки | `tapTypeSwipeAndScrollInABankAreRefused`, `bankScreenGoesToNoModelLocalOrCloud`, `openingABankOnRequestWorksAndThenItsScreenIsWithheld`, `aBatchStopsWhenItReachesABank`, `anAppNamedAsABankIsRefusedByItsLabel`, `ordinaryAppsAreStillOperated` — №79 зелёный |
| Отключить нельзя | Нет настройки, флага или параметра конструктора: правило в коде | ревью diff |
| Строка через tr() | `BankAppPolicy.userMessage()` = tr(en, ko); в `tools/i18n/ru.json`: «Это банковское приложение. ГОЛОС не управляет им — дальше сам пользователь.»; `LangRu.kt` пересобран через `check_tr.py --generate` | `userLineIsLocalized`; шаг «Russian translation check» в №79 прошёл успешно |
| К1 | BankAppPolicyTest и все прежние тесты зелёные | №79: 1956/0 упавших |
| К2 | см. п. «Точка встраивания» ниже | — |
| К3 | Список хранится в коде; в BankAppPolicy нет сети, логов, Android API | `policyHasNoNetworkOrTelemetry` (проверяет исходник); NetworkAuditTest зелёный |

### Точка встраивания (К2)

Файл `app/src/main/java/com/phoneuse/agent/ToolExecutor.kt` (строки на f375394):
- **стр. 370** `refuseBank(tool, key, screen)` — единая проверка: вызывает `BankAppPolicy.allows(...)`, при запрете записывает уведомление и бросает `WithheldScreen` (уже существующий механизм «экран скрыт, ничего не сделано»).
- **стр. 1029–1031** `privateScreen()` → `isBankScreen()` — через неё проходит **каждый** экран, который уходит модели: `screenResult()` (результат любого действия, `get_screen`, `observe()`, первый взгляд AgentLoop и помощника Helper, экран после прерывания) и `screenshotTool()`. Проверка стоит до `CloudScreenGuard`, поэтому действует и для локальной, и для облачной модели.

Где вызывается `refuseBank` (все пути инструментов экрана):
- стр. 284 — вход `executeInner` для всех SCREEN_TOOLS (tap, long_press, type_text, scroll, swipe, pinch, rotate, two_finger_swipe, batch);
- стр. 357–360 `liveScreen()` — живой экран перед действием у tap, long_press, type_text, scroll, swipe, pinch (проверка до проверки захвата экрана, чтобы банк с FLAG_SECURE получил именно «банковское» уведомление);
- стр. 578 — `twoFingerStep` (rotate, two_finger_swipe);
- стр. 485 — press_key: разрешены только home, recents, notifications, quick_settings; back запрещён;
- стр. 920 и 980 — шаги batch со 2-го (после обновления экрана) и ожидание метки `awaitTarget`.

Почему путей мимо нет: все инструменты, работающие с экраном, — это `ScreenModule` внутри `ToolExecutor`; помощник (Helper) и AgentLoop вызывают только `executor.execute()` / `executor.observe()`; остальные модули реестра (`ToolRegistry`: файлы, память, телефон, сообщения, коннекторы, рутины, сводка) экран не читают и по нему не нажимают. `open_route` (PhoneModule) только открывает карту, а экран после него идёт через `screenResult`. `liveScreenHash`/`liveFingerprint` дают модели не содержимое, а хеш для ожидания.

Проверенные инструменты: tap, long_press, type_text, scroll, swipe, pinch, rotate, two_finger_swipe, batch, press_key, get_screen, screenshot, open_app, open_uri, open_route, wait, list_apps.

## 2. Изменённые файлы

- `app/src/main/java/com/phoneuse/risk/BankAppPolicy.kt` — новый.
- `app/src/main/java/com/phoneuse/agent/ToolExecutor.kt` — встраивание.
- `tools/i18n/ru.json`, `app/src/main/java/com/phoneuse/i18n/LangRu.kt` — строка для пользователя.
- `app/src/test/java/com/phoneuse/risk/BankAppPolicyTest.kt` — новый, 11 тестов.
- `app/src/test/java/com/phoneuse/agent/PointRiskReviewTest.kt`, `CoordinateRiskTest.kt` — изменены (см. п. 3).

build.gradle.kts, AndroidManifest.xml, strings.xml, workflow — не тронуты.

## 3. Решения, принятые самостоятельно

1. **Пакеты только проверенные.** Каждый пакет сверял по зеркалам Google Play/RuStore. Не подтвердил пакеты DSK Bank, UniCredit Bulbank, Газпромбанк, Райффайзен РФ — их в списке нет, они ловятся по метке («DSK», «Bulbank», «Банк», «Райффайзен») или по «bank» в пакете. Корейские пакеты взяты из `RiskGuard.payPackages` (исходный проект).
2. **Эвристика блокирует с запасом.** Ложное срабатывание означает лишь «дальше сами». Исключения для «pay»: display, replay, autoplay, payload. Play Store (`com.android.vending`) не блокируется: иначе агент не сможет ставить приложения.
3. **Два старых теста изменены.** `CoordinateRiskTest.unlabeledPointInAPayAppConfirmsAsMoney` и `PointRiskReviewTest` (свайп-слайдер в банке, свайп по списку) проверяли подтверждение MONEY в Toss и KB Bank. Теперь там действие запрещено целиком, поэтому тесты переведены на `com.android.vending` — это pay-пакет RiskGuard, который агент по-прежнему ведёт. Проверка MONEY остаётся рабочей.
4. **Метка приложения** берётся из `installedApps()` один раз за запуск, с кешем; при ошибке не кешируется.
5. **press_key back** запрещён: он может закрыть или подтвердить диалог банка. Без последнего экрана он читает экран заново (одно лишнее чтение только для back).
6. **Падение №77**: тест открытия получал из подделки экран чата вместо банка. Исправлено через `snapshotHook`: банк показывается только после `launchApp`.

## 4. Риски и что не проверено

- **На телефоне не проверено.** Метки и пакеты реальных банков, поведение банков с FLAG_SECURE (такой банк и раньше скрывал экран, теперь уведомление «банковское»).
- **Цена первого чтения:** один вызов `installedApps()` за запуск, на бюджетном телефоне это сотни мс. Можно ускорить через `DeviceController.appLabel(pkg)` на PackageManager (правка OverlaySession и AccessibilityDeviceController) — отдельной карточкой.
- **open_uri** разрешён: «открыть по запросу». Deep link в банк с параметрами платежа теоретически может начать операцию. UriRisk спрашивает подтверждение для ссылок с query или фрагментом, но не запрещает.
- **Платёжный лист Google** внутри других приложений (`com.google.android.gms`) не блокируется: gms также показывает вход и выбор аккаунта. Остаётся на RiskGuard (MONEY с подтверждением).
- **Пользователь сам прикладывает экран** (AttachmentStore.recentScreen, боковая кнопка) — это действие пользователя, а не агента; не блокируется.
- **Back при смене приложения:** если пользователь сам переключился в банк после последнего чтения, press_key back судится по последнему экрану модели.
- Приложения с нейтральными названием и пакетом, которых нет в списке, не распознаются (нужно пополнять `KNOWN_PACKAGES`).

## 5. Что нужно изменить в чужих файлах

Ничего обязательного. Предложение на будущее: `DeviceController.appLabel(packageName)` с реализацией через PackageManager (файлы `service/AccessibilityDeviceController.kt`, `app/OverlaySession.kt`).
