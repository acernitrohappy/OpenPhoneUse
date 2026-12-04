# Отчёт K39 — понятные сообщения, когда мозг не готов

Ветка `golos/k39-soobshcheniya` (от `golos-0.4` = 0.5.0, `d3d399d`).

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| Поручение без мозга говорит причину | `AgentRunner` при `backend == null` вызывает `notReady()` → `BrainReadiness.whyNot()`. Причины: (а) `PhoneModelMissing` «Модель на телефоне ещё не скачана. Откройте Настройки → Скачать модель (по Wi-Fi)»; загрузка идёт → `PhoneModelDownloading` «Модель скачивается: N%. Дождитесь окончания» (а также «ждёт Wi-Fi / сеть», «проверяется»); (б) `PcUnavailable` — ГОЛОС ПК включён, не отвечает, модели нет; (в) `CloudSignIn` — прежний текст про вход/ключ. Плюс `ComputerNotSetUp` для «Мой компьютер» без адреса. Префикс «Статус: не выполнено.» сохраняется (`TaskReply.failure`, K34). | `BrainReadinessTest` (10 тестов), прогон GOLOS build 47427879975 — success |
| Кнопка в чате | Под ответом «не выполнено» — кнопка «Скачать модель» / «Открыть настройки» (`ReplyExtras.brainFix`, хранится в `cards_json`, как `planUsageLimit`). Нажатие → `BrainFixRequests` → `MainActivity` открывает менеджер моделей или Настройки. | `BrainReadinessTest.theFixIsStoredWithTheReply` |
| Баннер на главном | `BrainBanner` над микрофоном с той же причиной и кнопкой («Скачать модель» / «Показать загрузку» / «Открыть настройки»). Пока мозг не готов, под микрофоном нет примеров поручений: «ГОЛОС пока не может выполнять поручения. Сначала сделайте то, что написано выше»; имя микрофона для TalkBack — то же. Состояние: `AgentRunner.brainProblem()`, обновляется каждые 15 с (3 с, пока идёт загрузка), только когда приложение на экране. ГОЛОС ПК опрашивается (проба 3 с) только если он один мог бы взять задачу. | `theBannerShowsOnlyWhenATaskCouldNotStart`, `theMicDoesNotPromiseWhileNotReady`, `theRunnerSaysTheReason` |
| Остановившаяся загрузка | `StallWatch`: размер `.part`-файла не растёт > 60 с → строка «Загрузка остановилась — проверьте Wi-Fi», пояснение «„Продолжить" докачает с N%. Если сервер не поддерживает докачку, загрузка начнётся заново. Файл в любом случае проверяется (SHA-256).» и кнопка «Продолжить» (`ModelManager.resume`: задание заменяется, part сохраняется). | `StallWatchTest` (4 теста) |
| Докачка | Проверено: загрузчик уже умел Range-докачку (K11): `.part`, `Range: bytes=N-`, проверка `Content-Range`, при 200 — заново с нуля, SHA-256 всего файла в конце. Логика проверки не менялась. | `ModelDownloaderTest.continueAfterAStallAsksOnlyForTheRest`, `aResumedDownloadIsStillCheckedWhole` (повреждённый part → ChecksumMismatch, файл удалён) + прежние тесты докачки |
| Тексты | Через `tr()` + `tools/i18n/ru.json` (15 строк) + `python3 tools/check_tr.py --generate`: MISSING 0. | шаг «Russian translation check» — success |
| К1 GOLOS build | зелёный | прогоны **47427879975** (06f42db) и **47432112317** (ed448b6) — success |
| К2 юнит-тесты | 3 причины, баннер, хранение кнопки, обнаружение остановки, докачка | в том же прогоне |
| К3 e2e | `golos/k39-*` добавлен в триггеры `golos-agent-e2e.yml`. Прогон 47427880316: level-a success, level-b success; release-check — failure до компиляции: Gradle не скачал плагин `org.jetbrains.kotlin.plugin.compose:2.4.21` из репозиториев (сбой сети раннера). Перезапустить из среды нельзя (HTTP 403), поэтому прогон запущен заново коммитом отчёта: **47432112239 (ed448b6) — success** (release-check, level-a, level-b). | 47432112239 — success |

## 2. Изменённые файлы
- `app/src/main/java/com/phoneuse/app/BrainReadiness.kt` (новый): `BrainFix`, `BrainProblem`, `BrainReadiness`.
- `app/src/main/java/com/phoneuse/app/AgentRunner.kt`: ветка «нет мозга» → `notReady()`; `brainFacts()`, `brainProblem()`; `RunState/EndOfRun.brainFix`; убран `NOT_SIGNED_IN`/`notSignedIn` (текст перенесён в `BrainProblem.CloudSignIn` без изменений).
- `app/src/main/java/com/phoneuse/chat/ChatModels.kt`, `chat/CardsColumn.kt`: поле `brainFix`.
- `app/src/main/java/com/phoneuse/model/manager/ModelManager.kt`: `resume()`, `llmDownload()`, общий `request()`.
- `app/src/main/java/com/phoneuse/model/manager/ModelStatus.kt`: `StallWatch`.
- `app/src/main/java/com/phoneuse/ui/settings/ModelManagerScreen.kt`: остановка, «Продолжить».
- `app/src/main/java/com/phoneuse/ui/home/BrainBanner.kt` (новый), `GolosHome.kt`, `HomeText.kt`; `ui/chat/ChatScreen.kt`, `ui/chat/MessageList.kt`; `ui/MainActivity.kt`.
- `tools/i18n/ru.json`, `app/src/main/java/com/phoneuse/i18n/LangRu.kt` (сгенерирован).
- `.github/workflows/golos-agent-e2e.yml`: триггер `golos/k39-*`.
- Тесты: `app/BrainReadinessTest.kt`, `model/manager/StallWatchTest.kt` (новые), `model/manager/ModelDownloaderTest.kt` (+2), `ui/home/K36InterfaceTest.kt` (1 строка, см. ниже).

## 3. Решения
- Причина считается чистой функцией (`BrainReadiness`), а не в теле `run()`: тело уже на пределе D8, туда добавлены 2 строки.
- (б) = ГОЛОС ПК в паре, включён, облако разрешено, проба не прошла, модели нет. Если ПК выключен приватностью, причина — (а), а строка K37 «не используется: облако выключено» остаётся. Строку K37 «работаю на модели телефона» при отсутствии модели убираю — она была бы неправдой.
- Если загрузка идёт, сообщение о загрузке важнее сообщения про ПК.
- Заголовок «Скажите, что сделать» оставлен (по нему e2e и снимки K36 находят главный экран); «не обещает выполнить» сделано подписью под микрофоном и его именем для TalkBack. Поэтому в `K36InterfaceTest` строка поиска `BigMic(voice)` заменена на `BigMic(voice, label = micTitle)`.
- Облако разрешено, но не настроено — баннер с прежним текстом; облако настроено, но выключено приватностью — баннер с текстом `PrivacyPolicy.CLOUD_OFF` (как говорит задача, K08). Поручение для этого случая не менялось.
- Остановка определяется по размеру `.part`-файла, а не по прогрессу WorkManager (тот меняется раз в 1 % ≈ 26 МБ — на медленной сети был бы ложный «стоп»).
- «Продолжить» = замена задания (`ExistingWorkPolicy.REPLACE`) без отметки отмены: part сохраняется, новый запуск просит остаток через Range.

## 4. Риски и непроверенное (только на телефоне)
- Вид баннера, кнопки в чате и «Продолжить» на реальном экране не проверены; e2e не открывает главный экран без модели.
- В эмуляторных сценариях K36 (01, 05, снимки) без модели теперь виден баннер над микрофоном: блок «Последние задачи» смещён вниз. Тексты, которые проверяют сценарии, не менялись; на моей ветке эти сценарии не запускаются.
- `REPLACE` при «Продолжить»: старое задание отменяется кооперативно (вызов OkHttp отменяется сразу). Если старый поток успеет дописать байты после старта нового, `Content-Range` не совпадёт или SHA-256 не сойдётся — файл удалится, модель не подключится («файл повреждён, повторите»). Порченая модель не подключится.
- Главный экран раз в 15 с читает настройки и WorkManager; при выбранном и молчащем ГОЛОС ПК раз в 15 с шлёт 3-секундную пробу в локальную сеть (адрес из пары, новых адресов нет).
- Старые сообщения из 0.5.0 остаются с прежним текстом и без кнопки.

## 5. Чужие файлы
Не требуется. `app/build.gradle.kts`, `golos-build.yml`, `golos-release.yml`, `agent/AgentLoop`, `GoalGuard`, `risk/*` не тронуты. `PcBackend.kt` (K37) не менялся: проверка «ПК выбран» повторена в `BrainReadiness.pcChosen` (то же условие, что в `PcBrain.choose`).
