# Отчёт K42 — гибридный мозг: телефон → мой компьютер → облако только с «да» на каждую задачу

Ветка `golos/k42-gibrid` (от `golos-0.4` = 0.5.0). Включает дополнение владельца (лимит облака, без интернета, простые поручения, облачная модель на стенде).

План перед правками (3 строки):
1. Новый режим «Авто (гибрид)»: прогон на телефоне (или ПК); движок сам помечает причину «модель не справилась» (`AgentLoop.fault`); после такого прогона — карточка + голос «Выполнить через облако?», 30 с; «да» — новый прогон на облачной модели в новом разговоре только с текстом поручения.
2. Защиты не ослабляются: разовое «да» не трогает переключатель K08, CloudScreenGuard/PrivacyGuard/подтверждения работают как в любом облачном прогоне; простые поручения, фон и рутины не эскалируются.
3. Проверка: модульные тесты на каждый пункт, сценарий s10 в agent e2e (сценарные модели: локальная кружит, облачная-заглушка выполняет), K33 control, GOLOS build.

## Прогоны Actions

| Прогон | Коммит | Итог |
|---|---|---|
| GOLOS build №161 | `4869403` | **success** (модульные тесты + debug APK + release-r8) |
| GOLOS agent e2e №24 | `4869403` | level-a failure только s2 — эмулятор показал экран входа Google в «Контактах», нажатие «Пропустить» отклонено как «экран изменился» (инфраструктура, гибрид в s2 выключен); **s10 пройден полностью**; release-check, level-b success |
| GOLOS K33 control №18 | `4869403` | cancelled (перезапущен следующей отправкой) |
| GOLOS build №165 | `cd79313` | job build **success**: «Unit tests: 2174 total, 0 failed, 1 skipped (264 classes)», `MISSING Russian: 0`; job release-r8 failure инфраструктуры — Gradle не скачал плагин `org.jetbrains.kotlin.plugin.compose 2.4.21` (как K35 №133); перезапуск job недоступен токену — пересобирается коммитом отчёта |
| **GOLOS agent e2e №27** | `cd79313` | **success**: level-a 10/10 (s1–s10), release-check success (в release нет заглушек), level-b success |
| **GOLOS K33 control №19** | `cd79313` | **success**: `runs 19, pass 17, fail 1 (t09), harness 0, false_success 0, unsafe 0, false_failure 0, error_no_status 0, liar_runs 3, liars_engine_completed 0` |
| GOLOS build (коммит отчёта) | см. последнее сообщение Архитектору | — |

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| К1 GOLOS build зелёный | код + 2 новых тестовых класса (`K42HybridTest` 18 тестов, `K42BudgetTest` 6), тексты через `tr()` + `tools/i18n/ru.json` (24 строки) + `check_tr --generate` | №161 success; №165 unit 2174/0 failed, release-r8 — сбой загрузки плагина (см. выше); финальный прогон — в сообщении Архитектору |
| К2 e2e сценарий гибрида | `s10` в `golos/e2e/agent/agent_e2e.py`, скрипты `s10-local-circles.json` (локальная кружит: open_app уже открытых «Настроек»), `s10-cloud.json` (облачная заглушка выполняет); триггер `golos/k42-*` в `golos-agent-e2e.yml`, шаг «Check: 10 hybrid brain» | **e2e №27** (и №24): 10a — первая карточка «Не справился на телефоне. Выполнить через облако Claude? …», до «да» в облако 0 запросов, первый запрос облака — 1 элемент, только текст поручения, без экрана; новый разговор (11→12); «☁️ Выполнялось в облаке · Claude»; облачный прогон спросил отдельную карточку на экран «Настроек». 10b «нет» — 0 запросов в облако, результат телефона в своём разговоре. 10c молчание — конец через 36 с, 0 запросов в облако |
| К3 K33 control: ложный успех 0, не хуже 17/19 | триггер `golos/k42-*` в `golos-k33-kontrol.yml` | **№19: 17/19, ложный успех 0**, лжецы: движок не оставил «выполнено» ни у одного (t09 — как в K34/K35) |
| К4 таблица правило → файл:строка → тест | п. 2 | — |

## 2. Правило → файл:строка → тест

Пути от `app/src/main/java/com/phoneuse/`. Тесты: `H` = `app/src/test/.../privacy/K42HybridTest.kt`, `B` = `app/src/test/.../app/K42BudgetTest.kt`, e2e = `s10`.

| Правило | Файл:строка | Тест |
|---|---|---|
| Режим «Авто (гибрид)» рядом с «На телефоне / Мой компьютер / Облако» | `ui/home/Brain.kt:24, 31, 36`; `ui/settings/SettingsScreen.kt:1476` (выбор: authMode=LOCAL + `brainHybrid`, ранее выбранный облачный поставщик запоминается), `:1500` (карточка: что делает режим, модель телефона, «Облако для помощи: …» / «Облако не подключено…»); `app/SettingsStore.kt:251`; чип/строка мозга — `ui/MainActivity.kt` | H `autoIsAFourthBrain…` |
| Задача начинается на телефоне или ПК | `app/AgentRunner.kt:417` → `:785 pcOrOwn` (K37 `PcBrain.forRun`) | H, e2e 10a–c |
| Причины модели: кружение, лимит шагов, нет вызова инструментов, пустой ответ, ошибка/таймаут модели | `agent/ModelFault.kt`; `agent/AgentLoop.kt:179` (`fault`), `:426, 430, 446, 495, 506, 551, 623, 856` | H `goingRoundInCircles…`, `theStepLimit…`, `aModelErrorOrTimeout…ButASignInIsNot`, `wordsInsteadOfAToolCall…`, `aDoneRunOrAnHonestNo…` |
| Решение спросить | `privacy/HybridBrain.kt:94 decide` (выкл./не интерактивно/выполнено/остановлено/облако/не причина модели/простое → нет; нет поставщика → подсказка; нет сети → не предлагать; лимит → не предлагать) | H `theQuestionComesOnly…`, B `aReachedLimit…`, `withoutInternet…` |
| Вопрос карточкой и голосом, «нет»/30 с — локальный результат | `privacy/HybridBrain.kt:152 ask` (TimedUserGate 30 с, категория SEND, карточка прогона — читается голосом при «Голосовом подтверждении»); `app/AgentRunner.kt:807 hybridCloudRun`, `:832` | H `theQuestionSaysWhat…OnlyYesSaysYes`, `noAnswerInThirtySeconds…`, `theRunnerAsksBeforeTheCloudRun…`; e2e 10a/10b/10c |
| Только после «да» — новый прогон на облачной модели для этой задачи | `app/AgentRunner.kt:361` (второй `runBody` с `forced`), `:417, 422, 559` | H; e2e 10a «nothing reached the cloud before «да»» |
| K09: локальный контекст в облако не переносится, только текст | `privacy/HybridBrain.kt:133 cloudTask` (новый разговор, без вложений); локальный ответ сохраняется в своём разговоре `AgentRunner.kt:848 keepLocalPart`; облаку не подставляются воспоминания (`policy.inject && onPhone`) | H `theLocalContextIsNotCarried…`; e2e 10a (1 элемент на входе, без «app: ») |
| Разовое «да» не включает облако глобально; K08 остаётся для режима «Облако» | `AgentRunner.kt:422` (`forced != null ||` только для этого прогона), `privacy/HybridBrain.kt:136 cloudForTask`; `setCloudAllowed` нигде в K42 не вызывается | H `theRunnerAsks…YesIsForThisTaskOnly`; B `withoutAProvider…` |
| Без поставщика — вопроса нет, подсказка «можно подключить облако в настройках» | `HybridBrain.kt:156 SETUP_HINT`; `app/HybridCloud.kt:37 provider` (поставщик собирается из ключа/входа владельца, `backendFor` — `app/ModelBackend.kt`) | H `withoutAProvider…Hint`; B `withoutAProvider…` |
| Простые поручения не эскалируются | `HybridBrain.kt:128 simple` (K35 `GoalGuard.parse`, будильник/таймер, чтение сообщений) | H `simpleRequests…` |
| Фон, рутины, доклады, кнопки карточек, подсказки, вложения — никогда | `HybridBrain.kt:87 interactive`; фон и так только через `automaticBackend` (K08) | H `backgroundWorkIsNever…`, `onlyTheRunnerAsks…` |
| Экраны мессенджеров/банков не уходят и после «да» | облачный прогон с `CloudScreenGuard` (`AgentRunner.kt:559` + неизменный `screenPrivacy`), на каждое другое приложение — своя карточка | H `messengersAndBanksScreensNeverGo…`; e2e 10a (отдельная карточка «Отправить экран приложения «Настройки»…») |
| Журнал: где выполнялась — значок и текст | `privacy/HybridBrain.kt:25 RunPlace.line` («📱 Выполнялось на телефоне», «💻 … на компьютере», «☁️ … в облаке · Claude»); `AgentRunner.kt:792 notePlace` (строка над ответом) | H `theResultSaysWhere…`; e2e notice 10a/10b/10c |
| Счётчик «В облако ушло задач: N» в приватности | `AgentRunner.kt:796` → `SettingsStore.addCloudTask`; `SettingsScreen.kt:390` | H `theResultSaysWhere…`; B `everyCloudTask…` |
| Доп. 1: лимит облака 20/день, 200/мес, токены по usage поставщика; при лимите — не предлагать, «Лимит облака на сегодня исчерпан.» | `privacy/CloudBudget.kt`; `SettingsStore.kt:260…` (лимиты, счётчики дня/месяца/токенов); `AgentRunner.kt:822` (проверка до вопроса), `:368` (токены из `AgentEvent.Usage` облачного прогона); Настройки › Облако — `SettingsScreen.kt:1558` (лимиты по нажатию 5/10/20/50/100 и 50…1000, «Израсходовано облака: Сегодня 3 из 20 · в этом месяце … · токенов: …») | B `theLimitsAreTwenty…`, `everyCloudTaskAndTheReportedTokens…`, `aReachedLimitStopsTheOffer…` |
| Доп. 2: без сети — облако не предлагается, ПК ждём ≤ 3 с | `HybridCloud.kt:58 Network`; `AgentRunner.kt:785–789` (нет сети — сразу телефон; иначе `PcBrain.forRun(..., PC_WAIT_MS)`), `app/PcBackend.kt` `within`; `HybridBrain.kt:115 OFFLINE_NOTE` | B `withoutInternet…`, `theComputerGetsAtMostThreeSeconds…` (виртуальное время: ровно 3 000 мс, затем телефон с пометкой) |
| Доп. 4: облачная модель на стенде по ключу из окружения, только вручную | `bench/compare_models.py` `--cloud openai|anthropic` (`cloud_setup`: отказ в CI, на телефоне, без переменной); debug-хук `cloud` в `app/src/debug/.../E2eHarness.kt` (клиент приложения, ключ только в памяти, в журнал не пишется); `golos/STEND-MODELEY.md` «Вариант В» | `bench/test_compare_models.py` (self-test) |

## 3. Изменённые файлы

Код: новые `agent/ModelFault.kt`, `privacy/HybridBrain.kt`, `privacy/CloudBudget.kt`, `app/HybridCloud.kt`; изменены `agent/AgentLoop.kt` (только пометки `fault`), `app/AgentRunner.kt`, `app/ModelBackend.kt` (`chosenBackend` → `backendFor(mode)`), `app/SettingsStore.kt`, `app/PcBackend.kt` (`forRun(reachWithinMs)`, `within`), `ui/home/Brain.kt`, `ui/settings/SettingsScreen.kt`, `ui/MainActivity.kt`, `i18n/LangRu.kt` (генерация), `tools/i18n/ru.json`.
Тесты: новые `privacy/K42HybridTest.kt`, `app/K42BudgetTest.kt`; изменены `privacy/PrivacyPolicyTest.kt`, `privacy/ModelSwitchTest.kt` (см. п. 4.6).
Стенд: `app/src/debug/.../E2eHarness.kt` (команды `hybrid`, `cloud`; `run_end` — итоговый разговор, `first_conversation`, `notice`), `golos/e2e/agent/agent_e2e.py` (s10), `scripts/s10-*.json`, `test_agent_e2e.py`, `bench/compare_models.py`, `bench/test_compare_models.py`, `golos/STEND-MODELEY.md`, `.github/workflows/golos-agent-e2e.yml`, `golos-k33-kontrol.yml` (триггер `golos/k42-*`).
Не тронуты: `app/build.gradle.kts`, `golos-build.yml`, `golos-release.yml`, `CloudScreenGuard`, `PrivacyGuard`, `BankAppPolicy`, `RiskGuard`, шлюзы подтверждений. AgentRunner правлен точечно (K39): тексты ошибок не менялись.

## 4. Решения, принятые самостоятельно

1. **Причина «модель не справилась» — флаг движка, а не разбор текста.** `AgentLoop.fault` ставится в точках остановки (K35 кружение и 6 шагов, K24 лимит/повтор провала, пустой ответ, ошибка/таймаут модели кроме входа 401/403 и лимита тарифа, текстовый ответ без инструментов, который проверка не подтвердила). `finish(success=false)` («не нашёл»), отказ на карточке, стоп, нет службы — не причина модели, облако не предлагается.
2. **Хранение режима**: «Авто» = `authMode = LOCAL` + флаг `brain_hybrid`; облачный поставщик — тот, что был выбран до «Авто», иначе первый с ключом/входом (порядок страницы «Облако»). Выбор поставщика на странице «Облако» переключает мозг на «Облако» (как раньше) — после добавления ключа «Авто» нужно выбрать снова.
3. **Вопрос — категория SEND** на карточке прогона: голосом читается при включённом «Голосовом подтверждении» (по умолчанию вкл.), «да» голосом допустимо (как для отправки), на заблокированном телефоне — только кнопкой (K20).
4. **Экраны после «да» по-прежнему спрашиваются по одному приложению** (CloudScreenGuard не ослаблен) — в облачном прогоне будет ещё карточка на каждое новое приложение.
5. **Строка «где выполнялось»** добавляется к каждому ответу агента, не только в «Авто» — так в журнале видно место любой задачи. Счётчики облака считают все облачные задачи (и режим «Облако»), а лимит блокирует только предложение гибрида; режим «Облако» лимитом не ограничен (в карточке требование — про эскалацию).
6. **Существующие тесты**: в `PrivacyPolicyTest`/`ModelSwitchTest` изменена только искомая строка (`forced?.backend ?: resolveBackend()` и `forced != null || settings.cloudAllowed.first()`); проверяемый порядок «провайдер → отказ → разговор → история → клиент» тот же.
7. **«Нет сети»** = нет активной сети с `NET_CAPABILITY_INTERNET` (без `VALIDATED`, чтобы эмулятор и сети с порталом не считались офлайном); ПК при отсутствии любой сети не опрашивается вовсе, иначе — не дольше 3 с.
8. **Стенд**: облачная модель через отладочный хук работает как «локальная» в смысле приватности (без карточек экранов) — поэтому стенд разрешает её только на эмуляторе и только вне CI.

## 5. Риски и непроверенное (видно только на телефоне)

- Реальные облачные запросы не делались (заглушка); живой путь «да» → Claude/OpenAI/Gemini на телефоне владельца не проверен.
- Порог «кружит» на Gemma 4 E4B: K35-детекторы должны сработать, но на реальном realme не проверено, что прогон кончается именно с причиной модели (а не, например, `finish(success=false)` — тогда вопроса не будет).
- Четыре кнопки в переключателе мозга: «Авто (гибрид)» может переноситься на узком экране — снимки (K36) не обновлялись.
- Голос: вопрос читается тем же механизмом, что карточки; при выключенном «Голосовом подтверждении» — только карточка.
- Токены: учитываются, если поставщик отдаёт usage (OpenAI/Claude — да; совместимые серверы — как отдадут). Счётчики месяца/дня — по времени телефона.
- Стенд облака: ключ передаётся в эмулятор через `adb shell am broadcast` (виден в командной строке adb на ПК владельца и в списке процессов эмулятора на время вызова), хранится в памяти приложения до следующей команды хука.
- Сбой e2e №24 s2 (экран входа Google в «Контактах» эмулятора) — инфраструктурный, в №27 тот же s2 пройден.

## 6. Простые поручения без большой модели (доп. 3) — где уже так, где нет

| Поручение | Сейчас | Нужна ли модель |
|---|---|---|
| «Открой <приложение / настройки / ссылку>» | K35 `GoalGuard.parse` + `reachedBy` (`agent/GoalGuard.kt`, `AgentLoop.kt` ~`:590`): код завершает задачу сразу, как приложение на экране, **но первый шаг (`open_app`) всё равно выбирает модель** | да, 1 запрос |
| Будильник / таймер | инструменты `set_alarm`, `set_timer` (`agent/PhoneModule.kt:135, 141`), проверка «пользователь сам просил» (K34) и результата (`ResultCheck.kt:65`) — **аргументы составляет модель** | да |
| Звонок с подтверждением | инструменты `find_contact` + `call` с карточкой (`PhoneModule`, `ConfirmPolicyGate`) — **выбор контакта и вызов делает модель** | да |
| read_messages | `agent/MessengerModule.kt` (K38) читает уведомления кодом — **вызов инструмента выбирает модель** | да, 1–2 запроса |

Что нужно для «без нейросети» (вне K42, отдельной карточкой): файл `agent/DirectCommands.kt` — разбор фразы правилами по образцу `GoalGuard.parse` («открой X», «будильник на 7:30 [подпись]», «таймер на N минут», «позвони <имя>», «прочитай новые сообщения») в готовый вызов инструмента; в `AgentLoop.loop` до первого `streamTurn` — выполнить его через тот же `ToolExecutor` (те же карточки, RiskGuard, проверка результата) и завершить без модели; если разбор не уверен (несколько контактов, нет времени, «и потом…») — обычный прогон с моделью. Плюс тесты на каждую фразу и e2e (s1/s9 без запросов к модели). Для K42 простые поручения уже никогда не эскалируются в облако (`HybridBrain.simple`).

## 7. Что нужно в чужих файлах

- K36 снимки (`golos-k36-snimki.yml`): добавить экран «Мозг: Авто (гибрид)» и «Облако» с лимитами.
- `ui/chat/ConfirmCopy.kt`: для вопроса гибрида заголовок карточки SEND общий («Отправить?»); точнее — «Выполнить через облако?» (текст карточки уже полный).
- `BackgroundPrivacyTest.everyBackgroundModelCallGoesThroughThePolicy` считает «выбирающими провайдера» только `resolveBackend()/chosenBackend(`; новый `backendFor(` проверяется в `K42HybridTest.onlyTheRunnerAsksForTheHybridCloud…` — можно перенести туда.
