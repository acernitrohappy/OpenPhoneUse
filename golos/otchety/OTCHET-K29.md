# Отчёт K29 — закрытие находок приватности аудита 0.2

Ветка `golos/k29-privatnost` (от `golos-0.4`, релиз 0.4.1). Код: коммит `ced2058`, прогон GOLOS build №95 (id 47044557804) — **success** (check_tr + testDebugUnitTest + assembleDebug). Коммит с первой версией отчёта `4acd6ec` — прогон №98 (id 47045429257) success; итог по последнему коммиту — в сообщении Архитектору.
Пути от `app/src/main/java/com/phoneuse/`, тесты от `app/src/test/java/com/phoneuse/`.

## 1. Находка → файл:строка → тест → статус

| № | Что сделано | Файл:строка | Тест | Статус |
|---|---|---|---|---|
| 9 | Подсказки AppTips попадают в промпт только в локальном прогоне (`RunMemoryPolicy.tipHints = memoryOn && onPhone`, по умолчанию false). Облачный прогон подсказки не получает, но новые записывает (на телефоне). В шагах подсказки — роль элемента (последняя часть view id, иначе класс: `탭: dialog_name`, `탭: Button`), подпись и contentDescription не хранятся; для `type_text` — hint или id. | `app/RunMemoryPolicy.kt:27,56`; `app/AgentRunner.kt:458,587`; `agent/AgentLoop.kt:780-781,791-801,809` | `app/RunMemoryPolicyTest.appTipsReachTheModelOnlyOnThePhone`; `agent/AgentLoopTest.tipStepsKeepTheRoleNotTheContactName` | закрыта |
| 10 | Любой вызов коннектора без собственной карточки (MCP «только чтение», gmail_search, drive_*) в локальном прогоне — карточка SEND «Отправить запрос во внешний сервис: инструмент — все аргументы» (до 4000 знаков, с пометкой остатка). После сторонних данных (прогон или история) — то же в любом прогоне. Инструменты со своей карточкой (MCP с риском, gmail_send, gmail_draft) второй карточки не получают (`ConnectorTools.asksFirst`). `gmail_draft` теперь подтверждается как SEND: адресат, тема и весь текст. | `agent/ConnectorTools.kt:27,58-63,73-84`; `agent/ToolRegistry.kt:42`; `connectors/Connectors.kt:155`; `connectors/GoogleTools.kt:112-116,164` | `agent/ConnectorDispatchTest.onTheLocalModelEveryConnectorCallAsksFirst`, `.onACloudModelAReadAsksOnlyAfterThirdPartyText`, `.aConnectorThatAsksItselfGetsNoSecondCard`, `.outboundRule`; `connectors/GoogleToolsTest.gmailDraftCreatesADraftAndShowsACard`, `.aDeclinedDraftIsNeverStored` | закрыта |
| 11 | Карты не грузятся автоматически: вместо карты кнопка «Показать карту — загрузит плитки из интернета» (`OnlineMapGate`). Переключатель «Карты из интернета» в Настройки › Конфиденциальность, по умолчанию выкл. Под гейтом обе карты приложения: карточка мест (и большая карта, которая открывается только с неё) и карта зоны рутины. | `ui/cards/OnlineMap.kt` (новый); `ui/cards/PlacesCardView.kt:86`; `ui/routines/RoutineParts.kt:62`; `app/SettingsStore.kt:241,479,504`; `ui/settings/SettingsScreen.kt:413` | `ui/cards/OnlineMapTest` (5 тестов: умолчание, логика, текст кнопки, каждый `MapView(ctx)` внутри гейта, переключатель в настройках) | закрыта (UI — исходниками, см. п. 4) |
| 13 | FB Messenger (`com.facebook.orca`), Instagram (`com.instagram.android`), Discord (`com.discord`), Slack (`com.Slack`), VK (`com.vkontakte.android`, `com.vk.im`), MAX (`ru.oneme.app`) добавлены в `messengerPackages`: кнопка с частью `send` в view id или с короткой подписью «Send/Отправить/Изпрати/Enviar» — всегда строгий SEND, независимо от ИИ-судьи; работает и для значка без подписи. | `risk/RiskGuard.kt:377-387` | `risk/MessengerSendIdTest` (3 теста) | **частично**: конкретные id кнопок «Отправить» этих приложений подтвердить без телефонов не удалось (в справочных репозиториях их нет, в открытых источниках не нашёл). Выдуманные id не добавлял; применено правило по id-токену `send` и подписи. Имена пакетов проверены (MAX — по RuStore, Slack/Discord — по PokeClaw). |
| 17 | `geocode`: запрос нормализуется и отклоняется, если длиннее 120 знаков, содержит ссылку, e-mail, разметку/код или 7+ цифр подряд (телефон, карта, документ). После сторонних данных — карточка SEND «Найти место в OpenStreetMap: «запрос»»; без шлюза — отказ. | `agent/PhoneModule.kt:219-225,292-310` | `agent/PhoneToolsTest.geocodeAfterThirdPartyTextAsksWithTheQuery`, `.geocodeOnACleanRunGoesWithoutACard`, `.geocodeRefusesQueriesThatAreNotPlaces` | закрыта |
| 19 | Экспорт чатов: сначала диалог «Экспортировать чаты открытым файлом?» с предупреждением (файл не зашифрован, не класть в общие/синхронизируемые папки), затем системный выбор места (SAF, `ACTION_CREATE_DOCUMENT`). Запись в общую папку «Загрузки» через MediaStore удалена. | `chat/ChatExport.kt:70-87`; `ui/settings/SettingsScreen.kt:202-218,423,565-588`; `ui/MainActivity.kt:724` | `chat/ChatExportTest` → `ChatExportPlaceTest` (3 теста) | закрыта |
| 21 | `QuickActionsConfigActivity` открывается только если `AppWidgetManager.getAppWidgetInfo(id).provider` — ровно наш `QuickActionsWidgetReceiver` (а не любой провайдер нашего пакета), либо из нашего карандаша, подписанного `LaunchToken`; иначе `RESULT_CANCELED` + `finish()` до показа экрана. | `widget/QuickActionsConfigActivity.kt:68-87,117-133`; `widget/QuickActionsWidget.kt:123-132` | `widget/QuickActionsConfigAccessTest` (4 теста) | закрыта |

К1: на каждую находку есть тесты; check_tr зелёный (10 новых строк в `tools/i18n/ru.json`, `LangRu.kt` перегенерирован); GOLOS build №95 зелёный.

## 2. К3 — существующие подтверждения не ослаблены

RiskGuard (только добавлены пакеты), ConfirmPolicyGate, VoiceConfirmGate, BankAppPolicy не менялись. Карточек стало только больше. Изменённые старые тесты:
- `connectors/GoogleToolsTest.gmailDraftCreatesADraftAndShowsACard` — ожидание `confirms.isEmpty()` заменено на одну карточку SEND с адресатом и текстом: это прямое требование находки 10.
- `agent/ConnectorDispatchTest.FakeConnectors` — в подделку добавлен `asksFirst = true` (она и так всегда показывает свою карточку, как MCP-инструмент с риском). Ожидания трёх тестов K02 не менялись.
- `agent/AgentLoopTest.appTipsAreAddedOncePerAppAndASuccessfulDeviceTaskIsReported` — шаг подсказки `탭: A` → `탭: Button`: это требование находки 9 (роль вместо подписи). К подтверждениям отношения не имеет.

## 3. Изменённые файлы

main: `agent/AgentLoop.kt`, `agent/ConnectorTools.kt`, `agent/PhoneModule.kt`, `agent/ToolRegistry.kt`, `app/AgentRunner.kt`, `app/RunMemoryPolicy.kt`, `app/SettingsStore.kt`, `chat/ChatExport.kt`, `connectors/Connectors.kt`, `connectors/GoogleTools.kt`, `i18n/LangRu.kt` (генерируется), `risk/RiskGuard.kt`, `ui/MainActivity.kt`, `ui/cards/OnlineMap.kt` (новый), `ui/cards/PlacesCardView.kt`, `ui/routines/RoutineParts.kt`, `ui/settings/SettingsScreen.kt`, `widget/QuickActionsConfigActivity.kt`, `widget/QuickActionsWidget.kt`; `tools/i18n/ru.json`.
test: `agent/AgentLoopTest.kt`, `agent/ConnectorDispatchTest.kt`, `agent/PhoneToolsTest.kt`, `app/RunMemoryPolicyTest.kt`, `chat/ChatExportTest.kt`, `connectors/GoogleToolsTest.kt`, новые `risk/MessengerSendIdTest.kt`, `ui/cards/OnlineMapTest.kt`, `widget/QuickActionsConfigAccessTest.kt`.
Запретные файлы K30/K31 (build.gradle.kts, workflow, gradle/*, proguard, AgentPrompt, LocalPrompt*, ReplyModule) не трогал.

## 4. Решения, принятые самостоятельно

1. **9:** выбран вариант «в облако подсказки не подставлять вовсе» (а не «только облачные»): не нужна миграция БД подсказок. Запись подсказок в облачных прогонах сохранена — они остаются на телефоне и пригодятся локальной модели.
2. **10:** карточка для коннектора — категория SEND («данные уходят с телефона»): её не снимает переключатель «подтверждать изменения» и `user_authorized`. Если локальность прогона неизвестна (`modelIsLocal == null`), считается «локальный» — строже. Так как прогон с MCP-инструментами помечается сторонним с первого шага (AgentRunner), на практике **каждый** вызов MCP теперь с карточкой — и в облаке тоже. Gmail/Drive в облаке спрашивают только после сторонних данных (поверх прежней карточки PrivacyGuard «отправить почту в облако»).
3. **10:** gmail_send после gmail_draft — теперь две карточки (сохранить черновик, затем отправить). Сознательно: черновик тоже уходит на сервер Google.
4. **11:** нажатие «Показать карту» действует на эту карту, пока она на экране (`rememberSaveable`), не на все.
5. **17:** подтверждение после сторонних данных — в любом прогоне, а не только в локальном (запрос в Nominatim уходит в обоих случаях); формат проверяется всегда.
6. **19:** пароль на файл не делал (рекомендация «лучше»): SAF + предупреждение закрывают находку без своей криптографии.
7. **21:** карандаш виджета до K29 открывал редактор без widget id и после прежней проверки «пакет провайдера = наш» закрывался сразу. Теперь карандаш подписывает интент `LaunchToken` (как остальные кнопки виджетов) и работает; чужие приложения подпись подделать не могут.
8. **13:** Instagram, Discord и др. теперь в `messengerPackages`; `CloudScreenGuard` уже закрывал их экраны для облака, так что поведение облака не меняется.

## 5. Риски и непроверенное (видно только на телефоне)

- **13:** реальные view id кнопок «Отправить» в Messenger, Instagram Direct, Discord, Slack, VK, MAX. Messenger и Discord сделаны на Litho/React Native и часто не дают id вовсе — тогда работает правило по contentDescription («Send»/«Отправить»), а без него — прежняя эвристика строки. Проверить: `adb shell uiautomator dump` на экране чата каждого приложения, посмотреть `resource-id` и `content-desc` кнопки отправки; при необходимости добавить точные id отдельной карточкой.
- **11:** вид кнопки-заглушки и что osmdroid ничего не запрашивает до нажатия — проверить через NetGuard/прокси (нет `tile.openstreetmap.org` до «Показать карту»).
- **19:** поведение системного выбора файла на Samsung One UI (Мои файлы); Toast «Чаты экспортированы» после записи.
- **21:** лаунчер Samsung при первом размещении сетки передаёт id нашего провайдера — должен открываться; карандаш — должен открываться.
- **10:** число карточек при работе с MCP выросло: каждый вызов MCP спрашивает. Это по требованию; возможно, владельцу понадобится «разрешить этот инструмент до конца задачи» — отдельное решение.
- Compose-UI проверено только исходниками и сборкой (Robolectric в проекте нет).

## 6. Чужие файлы

Не потребовались.
