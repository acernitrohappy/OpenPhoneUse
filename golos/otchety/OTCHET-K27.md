# Отчёт K27 — имя ГОЛОС в коде, промптах и внешних сервисах

Ветка `golos/k27-imya` (от `golos-0.4`, `c27fc90`). Итог прогонов GOLOS build — в таблице и в последнем сообщении Архитектору.

Прогоны:
- **#86** (id 46984277329, `7f93df9`) — failure. Из 1993 тестов упали 2: `ToolSpecsPinTest` (хэши списка инструментов). Причина ожидаемая: в описании `finish.stay_in_app` сменилось имя. Новый тест `AppNameTest` и остальные исправленные тесты прошли.
- **#88** (id 46986260570, `2aeef0d`) — failure инфраструктуры: Gradle не скачал плагин `org.jetbrains.kotlin.plugin.compose:2.4.21` («not found in any of the following sources»). Тесты не запускались, код не менялся. Перезапустить прогон без новой отправки нельзя (`gh run rerun`: Resource not accessible by integration).
- Следующий прогон запускается этим коммитом с отчётом.

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| К1. GOLOS build зелёный, check_tr.py зелёный | Видимые тексты → GOLOS (en/ko) / ГОЛОС (ru): тексты `tr()` в `RoutinePermissions`, `PermissionCardView`, `ResultCard`, `DigestScreen`, `Permissions`, `SettingsScreen` (корейские окончания 를/가 подходят и к GOLOS: «골로스», как и «…유즈», кончается на гласную). Заголовок уведомления по умолчанию (`Notifier`), название виджета (`WidgetUi.appName` → и «Спросить ГОЛОС» в QuickAsk), подпись буфера обмена (`MessageList`), `<title>` страницы входа (`LoopbackServer`) теперь берут новое `APP_NAME` = `tr("GOLOS","GOLOS")` → «ГОЛОС» по-русски через ru.json. Экспорт чата: `"app": "GOLOS"` (машиночитаемое поле, без перевода). Промпты: `AgentPrompt` «You are GOLOS (ГОЛОС in Russian), the user's personal AI assistant on their phone.» и «the app returns to the GOLOS chat.», `ReplyModule` (finish.stay_in_app) «returns to the GOLOS chat». Остальной текст инструкций не менялся. Ключи `tools/i18n/ru.json` переименованы (значения уже были «ГОЛОС», их не трогал), `LangRu.kt` перегенерирован. | `python3 tools/check_tr.py` → `MISSING Russian: 0`, `unused: 0`, код 0; шаг «Russian translation check» в #86 и #88 — success. Тесты: `AppNameTest.nameInEveryLanguage`, `AgentPromptTest.assistantPersonaAndAnswerQuality` (новое начало, «returns to the GOLOS chat.», нет «OpenPhoneUse»), `NotifyTextTest`, `PlanAuthTest`, новые хэши `ToolSpecsPinTest`. Прогон — см. выше и последнее сообщение. |
| К2. `git grep OpenPhoneUse -- app/src/main` с объяснением | Осталось 4 места, все разрешены: | `git grep -n OpenPhoneUse -- app/src/main`: |
| | 1) `ui/settings/LicensesScreen.kt:82` — авторство, en: «GOLOS is based on OpenPhoneUse (MIT), © the OpenPhoneUse authors. Its own code is under the MIT License. …» | п. 5 карточки |
| | 2) `ui/settings/LicensesScreen.kt:83` — то же, ko: «GOLOS는 OpenPhoneUse(MIT, © OpenPhoneUse 개발자)를 바탕으로 만들었어요. …» | п. 5 |
| | 3) `i18n/LangRu.kt:409` — сгенерированная русская строка авторства «ГОЛОС основан на OpenPhoneUse (MIT), © авторы OpenPhoneUse. …» | п. 5 |
| | 4) `res/values/strings.xml:3` — XML-комментарий K25, пользователь его не видит | комментарий |
| | Новый тест `AppNameTest.noOldNameInMainCodeStrings`: лексер Kotlin (строки, raw-строки, вложенные строки в `${}`; пропускает комментарии, в том числе вложенные, и char-литералы) проходит по всем `.kt` в `src/main/java`. Строка с «OpenPhoneUse» допустима, только если это уведомление об авторстве; тест также проверяет, что уведомлений не меньше 4. `scannerSeesStringsNotComments` проверяет сам лексер. Ресурсы уже проверяет `IdentityTest.noOldNameInVisibleResources` (K25). | |
| К3. Что перерегистрировать у внешних сервисов | **Ничего обязательного.** См. раздел 3. | — |

## 2. Изменённые файлы

- Новый: `app/src/main/java/com/phoneuse/i18n/AppName.kt` (`APP_NAME`).
- Видимый текст / промпт / внешние имена: `agent/AgentPrompt.kt`, `agent/ReplyModule.kt`, `auth/PlanAuth.kt`, `auth/LoopbackServer.kt`, `mcp/McpOAuth.kt`, `chat/ChatExport.kt`, `notify/Notifier.kt`, `widget/WidgetUi.kt`, `ui/chat/MessageList.kt`, `app/ScreenAwake.kt`, `routine/RoutinePermissions.kt`, `ui/cards/PermissionCardView.kt`, `ui/cards/ResultCard.kt`, `ui/digest/DigestScreen.kt`, `ui/settings/Permissions.kt`, `ui/settings/SettingsScreen.kt`, `ui/settings/LicensesScreen.kt`.
- Только комментарии: `app/DailySummary.kt`, `app/ReturnPolicy.kt`, `app/SettingsStore.kt`, `assist/PhoneUseVoiceService.kt`, `assist/StubRecognitionService.kt`, `model/local/LiteRtLmEngine.kt`, `model/local/LocalPrompt.kt` (в нём «OpenPhoneUse» был только в KDoc, промпт Gemma строится из AgentPrompt), `notify/NotifyActionReceiver.kt`, `phone/NotificationTool.kt`, `phone/PhoneUseNotificationListener.kt`, `proactive/Nudge.kt`.
- `tools/i18n/ru.json`, `i18n/LangRu.kt` (генерация).
- Тесты: новый `test/.../i18n/AppNameTest.kt`; обновлены `agent/AgentPromptTest.kt`, `agent/PhoneToolsTest.kt` (комментарий), `auth/PlanAuthTest.kt`, `notify/NotifyTextTest.kt`, `agent/ToolSpecsPinTest.kt` (новые хэши).
- Этот отчёт.

Файлы K28 (`PhoneUseAccessibilityService.kt`, `PhoneUseApp.kt`, `diagnostics/*`, `DiagnosticsScreen.kt`, `overlay/*`), `app/build.gradle.kts` и workflow-файлы не тронуты.

## 3. Решения, которые я принял сам

1. **Внешние сервисы. Имена отображаемые, не идентификаторы, поэтому переименованы:**
   - `PlanAuth.AGENT_NAME` → `"GOLOS"`. Уходит как `agent_name_hint` только при **первом** входе аккаунта ChatGPT (`client_id = dynamic_agent_client`): OpenAI регистрирует под этим именем новый клиент `oaiapp_…`. Сервер узнаёт приложение по выданному `client_id`, не по имени. Redirect `http://localhost:1455/...`, `client_id`, scope не менялись. **Что увидит пользователь:** у аккаунтов, вошедших до K27, в списке подключённых приложений ChatGPT останется старое название «OpenPhoneUse». Чтобы стало «GOLOS», нужно выйти, отозвать доступ в настройках ChatGPT и войти заново. Регистрировать вручную ничего не нужно.
   - `McpOAuth` `client_name` → `"GOLOS"`. Это поле динамической регистрации RFC 7591, его показывают только на экране согласия MCP-сервера. Клиенты, уже зарегистрированные на серверах, сохранят старое имя до повторного входа. `redirect_uris` и `client_id` не тронуты.
   - `LoopbackServer` `<title>` → `APP_NAME`. Это локальная страница на 127.0.0.1, её видит только пользователь.
   - Схем URL, deep link, зарегистрированных redirect URI с «OpenPhoneUse» в коде нет. Проверено: `git grep` по main пуст, кроме мест из К2.
2. **Метки wake lock** `OpenPhoneUse:run/routine` → `GOLOS:run/routine`. Это технический тег (виден в `dumpsys power` и в статистике батареи), ни данные, ни логика от него не зависят. Переименовал, чтобы не держать старое имя в исключениях.
3. **Не тронуто, потому что это технические id:** классы `PhoneUse*`, каналы уведомлений по id (`phoneuse_*`), action-строки, ключи настроек, файлы БД, лог-теги `"PhoneUse"`, `ic_stat_phoneuse`. Видимые названия каналов («Task results» и др.) старого имени не содержали, менять было нечего.
4. **`APP_NAME` через `tr("GOLOS","GOLOS")`, а не `getString(R.string.app_name)`.** Тот же приём уже есть в `DRAWER_TITLE` (K21). Работает без Context (виджет, JVM-код), язык берётся из выбора в приложении, ключ «GOLOS» → «ГОЛОС» уже был в ru.json.
5. **Промпт:** «everyday AI assistant» → «personal AI assistant», по формулировке карточки. Остальные правила — байт в байт. Поэтому пересчитаны хэши `ToolSpecsPinTest` (там изменилось только имя в `finish.stay_in_app`) и с ними сбросится кэш промпта у облачных моделей при первом запросе.
6. **Строка лицензий en/ko** переписана как уведомление об авторстве, по смыслу как русская из K25.

## 4. Риски и что не проверено

- **Видно только на телефоне:** заголовок уведомления «ГОЛОС», подпись виджета и «Спросить ГОЛОС», страница входа ChatGPT/MCP (title вкладки), имя на экране согласия OpenAI при первом входе.
- **Поведение модели:** модель теперь представляется GOLOS/ГОЛОС. Влияние на качество ответов не измерялось (бенчмарк на устройстве не запускался).
- **Кэш промпта:** изменились первая строка INSTRUCTIONS и описание инструмента. Первый запрос после обновления будет без кэша.
- Лексер в `AppNameTest` упрощённый. Ложных срабатываний он не даёт: проверено тестом на комментарии, `"image/*"`, вложенные шаблоны, escape-последовательности и raw-строки. Экзотический синтаксис (имена функций в обратных кавычках с `'`) теоретически может сбить его до конца строки.

## 5. Что нужно изменить в чужих файлах

1. **`bench/run.py:276`** — `wait_service` ищет `label=OpenPhoneUse` в `dumpsys accessibility`. После K25 метка службы = `@string/app_name` (GOLOS/ГОЛОС), поэтому ожидание всегда уходит в тайм-аут или переключение службы. Нужно искать по имени компонента (`SERVICE`) или по `GOLOS|ГОЛОС`. Не моя карточка, не правил.
2. **`PhoneUseApp.kt:18`** (K28) — `userAgentValue = "PhoneUse/${VERSION_NAME}"`, User-Agent HTTP-запросов. Пользователь его не видит. Если нужен свой UA — `GOLOS/…`, внешние сервисы от него не зависят.
3. `bench/*.py`, `bench/tasks.json`, README/CONTRIBUTING/`docs/`, `release*.yml` по-прежнему называют OpenPhoneUse (см. отчёт K25, п. 5). В приложение это не попадает.
4. `VoiceState.kt:170-171` — в комментарии «Phone Use» (старое короткое имя). Пользователь его не видит, оставлено.
