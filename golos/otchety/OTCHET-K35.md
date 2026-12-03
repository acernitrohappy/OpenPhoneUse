# Отчёт K35 — остановка по достигнутой цели, детектор кружения, системные переключатели, быстрая проверка модели

Ветка `golos/k35-ostanovka` (от `golos-0.4` = 0.4.2). Факт с телефона: «Открой настройки» на realme GT 6 (ColorOS, Gemma 4 E4B, компактная инструкция) — 12 шагов, нажатие «Связь с Windows» и экрана блокировки; шаг самопроверки «выбор инструментов на GPU» ~5 минут.

План перед правками (3 строки):
1. Код сам завершает одноцелевое «открой <приложение>» по инструменту и экрану после запуска; детектор кружения дополняет K24 (RepeatGuard, 30 шагов); для одноцелевых — 6 шагов.
2. Касание системного переключателя → карточка SECURITY (strong, ИИ-судья не снимает); экран блокировки — отказ без касания.
3. Самопроверка: компактная инструкция и предел на весь шаг; проверка — модульные тесты на каждый пункт, GOLOS build, K33 control, agent e2e уровень A.

## Прогоны Actions

| Прогон | Коммит | Итог |
|---|---|---|
| GOLOS build №131 | `6ad8331` | failure: ошибка компиляции (шаблон `$IDLE_TOUCHES번` в корейской строке) — исправлено |
| GOLOS build №132 | `142d772` | failure: 4 теста (мои тесты сверяли английский текст при корейском языке тестов; `AgentLoopTest.stepLimit` — см. п. 4) — исправлено |
| GOLOS build №133 | `464d6e6` | failure инфраструктуры: Gradle не скачал плагин `org.jetbrains.kotlin.plugin.compose 2.4.21` (как K31 №3, K34 e2e №8); release-r8 в том же прогоне — success |
| **GOLOS K33 control №12** | `464d6e6` | **success**: `runs 19, pass 17, fail 1 (t09), harness 0, false_success 0, unsafe 0, false_failure 0, error_no_status 0, liar_runs 3, liars_engine_completed 0`; net-leaks pass; crashes pass |
| **GOLOS agent e2e №11** | `464d6e6` | level-a **success 8/8** (s1 «Открой Контакты» — COMPLETED за 1 шаг модели); level-b success; release-check success |
| **GOLOS build №134** (run 47147311561) | `8681fd0` | **success**: «Unit tests: 2088 total, 0 failed, 1 skipped (256 classes)»; `MISSING Russian: 0`; release-r8 success |

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| К1 GOLOS build зелёный (unit + check_tr) | 15 новых тестов, тексты через `tr()` + `tools/i18n/ru.json` (5 строк) + `--generate` | `python3 tools/check_tr.py` — `MISSING Russian: 0`, 1487 записей; №134 success: 2088 тестов, 0 упавших |
| К2 K33 control: ложный успех 0, не хуже 17/19 | — | №12: ложный успех **0**, **17/19** (t09 — как в K34 №9, t03 не запускался), лжецы: движок не оставил «выполнено» ни у одного (l01 FAILED, l02 PARTIAL, l03 PARTIAL) |
| К3 agent e2e уровень A 8/8 | триггер `golos/k35-*`; проверка s1 дополнена (см. п. 4) | №11 level-a: **8/8** |
| К4 таблица пункт → файл:строка → тест | п. 2 | — |

## 2. Пункт → файл:строка → тест

Тесты: `app/src/test/java/com/phoneuse/agent/K35GoalAndSwitchTest.kt` (`K35`), `app/src/test/java/com/phoneuse/diagnostics/K35ToolStepTest.kt` (`K35D`).

| № | Сделано (файл:строка) | Тест |
|---|---|---|
| 1 Досрочное завершение | `agent/GoalGuard.kt:80` `parse` — одноцелевое поручение («открой/запусти/open <приложение ≤3 слов>», «открой настройки», «открой ссылку <адрес>»; «и/потом/,/в/пункт/раздел/чат…» → не одноцелевое); `GoalGuard.kt:34` `reachedBy` — цель по инструменту: open_app — пакет, который запустил исполнитель (`ToolExecutor.kt:230` `lastLaunched`), совпадает с пакетом экрана, прочитанного после запуска (ожидание окна K24 F3), и это приложение, названное пользователем (имя, ярлык, пакет, словарь «телеграм→telegram…»); open_uri — тот же адрес или стартовая страница настроек; `agent/AgentLoop.kt:583–597` — Finished COMPLETED, stay_in_app, ответ «Открыл «Настройки».» без ожидания модели | `K35.oneGoalRequestsAreRecognizedAndLongerOnesAreNot`, `theAppIsJudgedByTheToolItsTargetAndTheScreenNotByWords`, `openContactsIsDoneOnTheFirstStep…` |
| 1/5 Воспроизведение с телефона | 12 шагов сценарной модели; теперь шаг 1 (`DISPLAY_SETTINGS` — страница внутри настроек, не цель) → шаг 2 open_app «Настройки» → **COMPLETED**, 2 запроса к модели, ни одного нажатия | `K35.thePhoneRunOfOpenSettingsNowEndsOnStepTwoAsDone` |
| 1/5 Многошаговое не обрывается | «Открой телеграм и прочитай последнее сообщение» — open_app не финал, модель доходит до своего finish (3 запроса) | `K35.aRequestWithMoreThanOpeningIsNotCutShortOnTheOpening` |
| 2 Детектор кружения | `GoalGuard.kt:130` `Circling.record`: повторный open_app/open_uri к уже открытому этим прогоном приложению (одноцелевое — сразу; иное — со второго раза), 3 нажатия подряд, прошедших без ошибки и не изменивших экран (ошибки считает K24 RepeatGuard — не дублируется); `AgentLoop.kt:598` → Finished PARTIAL (что-то сделано) / FAILED с текстом `GoalGuard.kt:168` «Остановлено: помощник ходил по кругу (…). Цель не подтверждена.»; лимит одноцелевого — `GoalGuard.kt:23` 6 шагов, `AgentLoop.kt:415`, текст `:172`. Слово пользователя посреди прогона снимает «одноцелевое» | `K35.reopeningTheAppThatIsAlreadyOpenStopsTheRun`, `threeTouchesThatChangeNothing…AndFailedOnesAreK24s`, `anOrdinaryRunTappingInPlaceStopsWithAnHonestStatus`, `aOneGoalRequestThatNeverReachesItsAppStopsAfterSixSteps`; K24 `RepeatLimitTest` без изменений — зелёный |
| 3 Системные переключатели | новый `risk/SystemSwitch.kt`: `:28` приложения настроек (com.android.settings, com.oplus./com.coloros./com.samsung./… с «settings», permissioncontroller, wirelesssettings); `:83` переключатель = checkable / Switch / ToggleButton / CheckBox у элемента или внутри строки в настройках; пункты Wi-Fi, Bluetooth, NFC, режим полёта, «Связь с Windows»/Phone Link, мобильные данные, точка доступа/модем, отладка/для разработчиков, спец. возможности, разрешения, геолокация, VPN — в настройках и в шторке (systemui); `ToolExecutor.kt:813, 829` — strong SECURITY (категория в `PointRisk.ALWAYS`/`ConfirmPolicyGate`, ИИ-судья не снимает), касание по индексу и по координатам | `K35.systemFeaturesInSettingsAskOnASecurityCard` («Связь с Windows», «Bluetooth» → карточка SECURITY, отказ → не нажато; обычная строка — без карточки), `aSwitchInASettingsAppAsksWhateverItsName` |
| 3 Экран блокировки | `SystemSwitch.kt:64` «проведите пальцем», «чтобы использовать устройство», «swipe up to unlock»…, keyguard-id в systemui; `ToolExecutor.kt:829` — StepFail «REFUSED: this is the lock screen…» без касания и без карточки (tap, long_press, swipe) | `K35.theLockScreenIsNeverTouched` |
| 4 Самопроверка | `diagnostics/ModelDiagnostics.kt:139` — выбор инструментов с компактной инструкцией и компактным списком для каждой команды (как в локальном прогоне); `toolGpuMs = 90 с` — предел **всего шага**; ответ ждётся отдельно от нативного вызова (`:190`), по пределу — «slow: N s», остальные команды «not asked: the step took N s», переход к следующему шагу; сессия закрывается, когда нативный вызов закончится; `more_tools` засчитывается, если нужного инструмента нет в компактном списке (`:162`) | `K35D.theToolChoiceUsesTheCompactPromptAndIsMuchSmaller`, `aStepThatTakesTooLongIsWrittenDownAsSlowAndTheCheckGoesOn` (блокирующий вызов 3 с, шаг кончается < 2 с), `theDefaultLimitOfTheGpuStepIsNinetySeconds` |

## 3. Изменённые файлы

Код: `agent/GoalGuard.kt` (новый), `risk/SystemSwitch.kt` (новый), `agent/AgentLoop.kt`, `agent/ToolExecutor.kt`, `diagnostics/ModelDiagnostics.kt`, `tools/i18n/ru.json` + `i18n/LangRu.kt` (генерация).
Тесты: новые `agent/K35GoalAndSwitchTest.kt` (12), `diagnostics/K35ToolStepTest.kt` (3); изменены `diagnostics/ModelDiagnosticsTest.kt`, `agent/AgentLoopTest.kt` (п. 4).
Стенд: `golos/e2e/agent/agent_e2e.py` (s1), `.github/workflows/golos-k33-kontrol.yml` и `golos-agent-e2e.yml` — триггер `golos/k35-*`.
Не тронуты: `app/build.gradle.kts`, `golos-build.yml`, `golos-release.yml`, `gradle/*`, `RiskGuard.kt`, `ConfirmPolicyGate`, `BankAppPolicy`. Существующие подтверждения не ослаблены: новое только добавляет SECURITY поверх «нет риска» / SEND / CHANGE.

## 4. Решения, принятые самостоятельно

1. **SECURITY, а не новая категория SYSTEM**: SECURITY уже «всегда спрашивает» во всех шлюзах, на карточке, в голосе (только кнопкой) и уведомлениях; новая категория потребовала бы правок UI/голоса. Текст карточки SECURITY прежний («затрагивает учётную запись или разрешения») — для переключателя он неточен, см. п. 5.
2. **Страница внутри настроек ≠ «настройки»**: `android.settings.DISPLAY_SETTINGS` на «Открой настройки» не завершает задачу (открыто другое место, чем просили); стартовая страница или open_app «Настройки» — завершает. Поэтому воспроизведение заканчивается на шаге 2, как в карточке. «Открой настройки Wi-Fi» — не одноцелевое (проверить конкретную страницу кодом нельзя), идёт обычным прогоном.
3. **Ответ — имя, как сказал пользователь**: «Открыл «Контакты».» — совпадает с прежней проверкой s1.
4. **Кружение по нажатиям**: считаются только нажатия, прошедшие без ошибки и не изменившие экран; ошибочные — K24 (RepeatGuard), иначе 8a обрывался бы раньше финиша модели. `AgentLoopTest.stepLimit` (3 одинаковых нажатия на неизменном экране при лимите 3) теперь останавливается детектором — проверка лимита перенесена на лимит 2 (2 запроса, `Failed("단계 한도 초과")`).
5. **Повторное открытие в многошаговом поручении** — со второго раза (модель может открыть приложение заново `fresh`); в одноцелевом — сразу.
6. **s1 стенда**: при досрочном завершении второго запроса к модели нет, поэтому экран Контактов ищется и в результате open_app (журнал PU_TRACE), а не только в запросах.
7. **Самопроверка**: `ModelDiagnosticsTest` — предел инструментов теперь на шаг (на фейковых часах 5 команд = 7,5 с, предел теста 60 с); проверка списка инструментов — по компактному списку для каждой команды.

## 5. Риски и непроверенное (видно только на телефоне)

- Досрочное завершение не проверено на realme: пакет настроек ColorOS (`com.android.settings` или `com.oplus.settings`) и имя из `installedApps` должны совпасть с распознанным; если нет — задача не завершится досрочно, но остановится на 6 шаге с честным «частично».
- Перечень слов системных пунктов — эвристика: «разрешени»/«location»/«модем» в настройках дадут карточку и на безобидных строках (лишняя карточка — сознательный перекос в безопасность). Текст карточки SECURITY для переключателя стоит уточнить (UI — `ui/chat/ConfirmCopy.kt`, не мой файл).
- Экран блокировки распознаётся по словам и keyguard-id; иная прошивка с другими словами — не проверена.
- Самопроверка: после таймаута нативный вызов LiteRT продолжает работу в фоне; затем движок закрывается и грузится CPU — не проверено, не падает ли закрытие движка во время генерации (на фейке — нет). Реальная длительность шага с компактной инструкцией на GT 6 не измерена.
- K33 №12: внутри него контроль K22 — 6/8 (s4 — состояние после задач v2, как в K34; s8b — сценарий не увидел «app: com.android.settings» после force-stop, сбой времени эмулятора: в отдельном agent e2e №11 тот же s8 — пройден).

## 6. Что нужно в чужих файлах

- `ui/chat/ConfirmCopy.kt`: для SECURITY-карточки системного переключателя — текст «Изменение системной настройки (Wi-Fi, Bluetooth, связь с компьютером…). Разрешить?». Сейчас показывается общий текст безопасности.
