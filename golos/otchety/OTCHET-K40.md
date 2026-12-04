# ОТЧЁТ K40 — наушники: ГОЛОС без рук

Ветка `golos/k40-naushniki` (от `golos-0.4` = 0.5.0, d3d399d). Основа: `OTCHET-K32.md` раздел 4 и `golos/e2e/phone/BLUETOOTH.md`.

Прогоны на коммите кода d539c90:
- **GOLOS build №160** (id 47430244382) — success: проверка перевода (check_tr), модульные тесты + debug APK, release-r8.
  Модульных тестов 2181 (было 2150 на d3d399d, GOLOS build №157, id 47384168110): **+31 тест, +6 классов K40, 0 упавших.**
- **GOLOS agent e2e №23** (id 47430244357) — success: level-a, level-b, release-check.

Коммит a3a684f (только `BLUETOOTH.md` и этот отчёт, код приложения тот же): **GOLOS build №164** (id 47432671224) — success;
**GOLOS agent e2e №26** (id 47432671444) — level-b success, release-check success, **level-a failure в сценарии 8b**
(«восстановление после ошибки»: после принудительного закрытия «Настроек» эмулятор показал экран с `app: null`, и
сценарный шаг не совпал — `K22 SCRIPT MISMATCH`). Это не код K40: на d539c90 с тем же APK-кодом level-a прошёл (№23), ни
один путь K40 в e2e не включается (нет гарнитуры, `LockedHandsFree` не активен), и такие же падения эмулятора есть у
соседних веток сегодня (K42 №24 — сценарий 2, K39 №22 — release-check). Перезапуск из среды разработчика закрыт (HTTP 403
на rerun и workflow_dispatch); прошу Архитектора перезапустить level-a №26, если нужен зелёный прогон на последнем коммите.

Коммит 58830bb (только отчёт): GOLOS build №171 (id 47439623351) — failure **до компиляции**: Gradle не скачал плагин
`org.jetbrains.kotlin.plugin.compose:2.4.21` из репозиториев (сбой сети/репозитория у GitHub Actions). Повтор — следующий
коммит этого отчёта; его номер и итог — в последнем сообщении Архитектору.

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| К1 GOLOS build зелёный (unit, check_tr, release-r8) | Код, тесты, 14 новых строк в `tools/i18n/ru.json`, `LangRu.kt` перегенерирован | Сборка №160 — success, все шаги обеих задач (build, release-r8) зелёные |
| К2 таблица «возможность → файл:строка → тест → проверить на телефоне» | Раздел 2 ниже; `golos/e2e/phone/BLUETOOTH.md` переписан под новое поведение (Б1–Б10) | Раздел 2 |
| К3 agent e2e не сломан | `golos/k40-*` добавлен в триггеры `.github/workflows/golos-agent-e2e.yml` | agent e2e №23 — success (A, B, release) на коде K40; №26 (тот же код + документы) — level-a упал на нестабильном сценарии 8b эмулятора, см. выше |

## 2. Возможности

| Возможность | Файл:строки | Тест | Проверить на телефоне |
|---|---|---|---|
| 1. Микрофон гарнитуры: выбор устройства (провод/USB > LE Audio > Bluetooth; «Телефон» — встроенный) | `voice/headset/MicChoice.kt:37-62` | `MicChoiceTest` (5 тестов) | BLUETOOTH.md Б2, Б3, Б7 |
| 1. Канал гарнитуры: Android 12+ `setCommunicationDevice` / `clearCommunicationDevice`, Android 11 SCO | `voice/headset/AndroidMicRouter.kt:58-98` (route), `:110-130` (clear) | — (Android API; логика вокруг — `RoutedSpeechToTextTest`) | Б2 с `adb shell dumpsys audio` |
| 1. Запись с выбранного входа (`AudioRecord.setPreferredDevice`) | `voice/SherpaSpeechToText.kt:188-192` | — | Б2, Б3 |
| 1. Ожидание канала и откат на телефон за ~1,5 с («Гарнитура» — 3 с): канал не поднялся или нет звука | `voice/headset/RoutedSpeechToText.kt:51-93` (start), `:118-152` (startInner/fallBack); правило `MicChoice.kt:68-89` | `RoutedSpeechToTextTest`: ожидание канала, откат без канала, откат без звука, поздний канал игнорируется, отмена во время ожидания | Б3 (наушники без Bluetooth-микрофона) |
| 1. Канал снимается на любом выходе (результат, ошибка, отмена, release, таймаут) | `RoutedSpeechToText.kt:95-116`, `:159-166`; `voice/VoiceRecognizer.kt:62-79`, `releaseRecognizer` | `RoutedSpeechToTextTest.the link is dropped on every way out` | Б2: после фразы устройство связи снято |
| 1. Переключатель «Голос → Наушники → Микрофон: авто / телефон / гарнитура» (по умолчанию авто) | `voice/headset/HeadsetSettings.kt`, `ui/settings/HeadsetScreen.kt:77-140`, строка в `SettingsScreen.kt:205, 275-279, 365` | `MicChoiceTest.an unknown stored mode is auto, the default` | Настройки → Голос → Наушники |
| 2. Фокус звука: ответ — `TRANSIENT_MAY_DUCK`, прослушивание — `TRANSIENT`, отдаётся после | `voice/headset/FocusMachine.kt:37-95` (решение), `voice/headset/HandsFree.kt:84-129` (AudioFocusRequest, USAGE_ASSISTANT); входы: `app/ReadAloud.kt:59-61` (speaking), `voice/VoiceRecognizer.kt:179-185` (listening) | `FocusMachineTest` (6 тестов) | Б4 |
| 2. Звонок/чужой фокус: ответ и прослушивание останавливаются, «приглушение» терпится | `FocusMachine.lost`, `HandsFree.kt:95-104` | `FocusMachineTest.a call taking the sound…` | позвонить себе во время ответа (по желанию) |
| 3. Перебивание кнопкой 🎤 — ответ замолкает сразу | `FocusMachine.listen(true)` → `StopAnswer` → `ReadAloud.stop()` (`HandsFree.kt:84-93`) | `FocusMachineTest.opening the microphone during an answer stops the answer` | Б5 (а) |
| 3. Перебивание кнопкой гарнитуры | `HandsFree.kt:131-174` (MediaSession только пока ГОЛОС отвечает/слушает/окно открыто), `voice/headset/HeadsetButton.kt:22-41` | `HeadsetButtonTest` (4 теста) | Б5 (б), Б6 |
| 3. Перебивание голосом | **Не сделано** — см. «Решения» | — | — |
| 4. Вызов кнопкой гарнитуры (`VOICE_COMMAND`, `VOICE_SEARCH_HANDS_FREE`), настройка по умолчанию выкл | `AndroidManifest.xml:135-155` (`android:enabled="false"`), включение — `HeadsetSettings.setButtonCall` (`setComponentEnabledSetting`); окно — `assist/HeadsetVoiceActivity.kt:77-151` | `HeadsetManifestTest` (2 теста) | Б8, Б10 |
| 4. На блокировке только ответы; любое действие — отказ «разблокируйте телефон» | `voice/headset/LockedHandsFree.kt`; включается `HeadsetVoiceActivity.kt:238-242`, снимается `:228`; проверка перед каждым инструментом `agent/ToolExecutor.kt:283-284` | `LockedHandsFreeTest` (4 теста: разрешены только `finish` и `device_status`; `tap`, `get_screen`, `open_uri`, `flashlight` отказывают **до** обращения к устройству; после конца работы всё как раньше; страж стоит первым в `executeInner`) | Б9 |
| 4. Ответ на вопрос с кнопки читается вслух (даже если «Читать ответы вслух» выкл) | `HeadsetVoiceActivity.kt` (`HandsFreeRun.ask`, `awaitAnswer`) | — (AppGraph, только телефон) | Б9, Б10 |

## 3. Изменённые файлы

Новые: `voice/headset/` — `MicChoice.kt`, `RoutedSpeechToText.kt`, `AndroidMicRouter.kt`, `FocusMachine.kt`, `HeadsetButton.kt`,
`HandsFree.kt`, `LockedHandsFree.kt`, `HeadsetSettings.kt`; `assist/HeadsetVoiceActivity.kt`; `ui/settings/HeadsetScreen.kt`;
тесты `app/src/test/.../voice/headset/{MicChoiceTest, RoutedSpeechToTextTest, FocusMachineTest, HeadsetButtonTest, HeadsetManifestTest}.kt`,
`app/src/test/.../agent/LockedHandsFreeTest.kt`.

Точечные правки: `voice/VoiceRecognizer.kt` (обёртка микрофона, сигнал «слушаю» в HandsFree), `voice/SherpaSpeechToText.kt`
(+4 строки: `setPreferredDevice`), `app/ReadAloud.kt` (+2: `HandsFree.install`), `agent/ToolExecutor.kt` (+2: страж),
`AndroidManifest.xml` (разрешение `MODIFY_AUDIO_SETTINGS`, активность), `ui/settings/SettingsScreen.kt` (+8: строка «Наушники»
и переход), `tools/i18n/ru.json` (+14), `i18n/LangRu.kt` (сгенерирован), `.github/workflows/golos-agent-e2e.yml` (триггер
`golos/k40-*`), `golos/e2e/phone/BLUETOOTH.md`, этот отчёт. `app/build.gradle.kts`, `golos-build.yml`, `golos-release.yml`,
`risk/*` не тронуты.

## 4. Решения, принятые самостоятельно

- **Маршрут микрофона — обёртка над любым распознавателем** (`RoutedSpeechToText`), а не правка `SherpaSpeechToText`:
  K41 параллельно меняет движки STT. В `SherpaSpeechToText` — одна строка `setPreferredDevice`; при слиянии её легко
  перенести в новый движок. Системный распознаватель (Google) тоже получает маршрут: на Android 12+ `setCommunicationDevice`
  переводит запись на Bluetooth-микрофон для всего приложения.
- **Сессия стартует после подъёма канала**, а не сразу: иначе `AudioRecord` откроется на микрофоне телефона. Цена —
  задержка начала на время подъёма SCO (обычно 0,3–1 с). Окно отката — 1,5 с («Авто»), 3 с («Гарнитура»: пользователь
  явно хочет гарнитуру, ждём медленные модели). «Нет звука» = не пришло ни одного кадра уровня/речи за окно (громкость не
  учитывается: в тихой комнате гарнитура с шумоподавлением даёт почти ноль, и откат по громкости ломал бы гарнитуру).
- **Режим звука телефона (`setMode`) не меняется** — только устройство связи. Меньше влияния на другие приложения.
- **Фокус по факту звучания** (`ReadAloud.speaking`), а не по вызову `speak()`: одна точка для обоих движков и для
  голосового подтверждения. Цена — приглушение начинается вместе с первым звуком ответа, а не за доли секунды до него.
- **Перебивание голосом не сделано.** Чтобы слышать пользователя во время ответа, микрофон должен быть открыт, пока
  играет голос ГОЛОС. С Bluetooth это значит держать канал SCO на всё время ответа (ответ тогда звучит в «телефонном»
  качестве 8/16 кГц), а с динамиком телефона нужен эхоподавитель (`VOICE_COMMUNICATION` + `AcousticEchoCanceler`), иначе
  ГОЛОС перебивает сам себя. Это отдельная работа с замерами на телефоне. Сделано обязательное: перебивание кнопкой
  гарнитуры и кнопкой 🎤.
- **Кнопка гарнитуры — две части.** (1) `MediaSession` ГОЛОС активна только пока он отвечает, слушает или открыто окно
  «без рук»: нажатие останавливает ответ / завершает фразу / слушает снова; в остальное время кнопки у плеера. (2) Вызов
  ГОЛОС голосовой командой гарнитуры — отдельная активность с фильтрами `VOICE_COMMAND` и `VOICE_SEARCH_HANDS_FREE`,
  **выключенная в манифесте** (`enabled=false`); переключатель «Вызов кнопкой наушников» включает компонент через
  `PackageManager`. Пока выкл, Android даже не предлагает ГОЛОС — поведение телефона как до K40.
- **Блокировка (безопасность).** Просьба с кнопки на заблокированном телефоне идёт как новая беседа (`Source.APP`, без
  чтения экрана), а на время её работы `LockedHandsFree` запрещает в `ToolExecutor` все инструменты, кроме `finish` и
  `device_status` (заряд/сеть/память — их показывает и экран блокировки). Модель получает отказ «LOCKED… tell the user to
  unlock» и отвечает «разблокируйте телефон». Флаг снимается по окончании работы (в `finally`). Выбор `Source.APP` вместо
  отдельного источника — потому что перечисление `Source` и `AgentRunner` принадлежат K42; при этом все действующие
  инструменты закрыты стражем, так что «доверие набранному тексту» у `Source.APP` ни на что не влияет.
- **Разблокированный телефон**: просьба уходит как с боковой кнопки (`AssistSession.sender`, `Source.ASSIST`) — все правила
  K09/K20 (отправка всегда с подтверждением, подсказки не авторизуют) действуют без изменений.
- **Ответ с кнопки читается вслух всегда** (если «Читать ответы вслух» выключено — читает окно «без рук»; если включено —
  читает `AgentRunner`, двойного чтения нет).
- **Настройки наушников — в своём файле SharedPreferences** (`golos_headset`), а не в `SettingsStore`: `SettingsStore`
  меняют K42/K41, и голосовой код читает режим без `suspend`.

## 5. Риски и что не проверено (только на телефоне)

- **Подъём канала Bluetooth на конкретных телефонах.** `OnCommunicationDeviceChangedListener` может прийти раньше, чем SCO
  реально пошёл; тогда сработает проверка «нет звука» и откат на телефон — безопасно, но микрофон гарнитуры не будет
  использован. Проверить Б2 с `dumpsys` на Samsung и Pixel.
- **Кнопка гарнитуры при прослушивании без звука.** Android отдаёт медиакнопки сессии приложения, которое последним
  играло звук. Во время ответа ГОЛОС играет — надёжно; во время прослушивания ГОЛОС не играет, и часть прошивок отдаст
  кнопку плееру. Проверить Б6.
- **Канал SCO и музыка.** Пока ГОЛОС слушает через Bluetooth, гарнитура в «режиме звонка»; музыка на паузе (фокус
  `TRANSIENT`). На некоторых гарнитурах после снятия канала звук возвращается с задержкой 1–2 с.
- **Вызов голосовой командой гарнитуры.** Какой интент шлёт конкретная гарнитура (HFP `VOICE_COMMAND` или долгое нажатие
  через `VOICE_SEARCH_HANDS_FREE`) и покажет ли Android выбор приложения — зависит от прошивки (Galaxy Buds — через
  Galaxy Wearable). Б8–Б10.
- **Окно поверх блокировки** (`showWhenLocked`, `turnScreenOn`) и запись звука с погашенного экрана: включаем экран,
  иначе Android 11+ не даёт микрофон фоновой активности. Проверить Б9 на погашенном экране.
- **Приватность на блокировке.** Инструменты закрыты, но в промпт модели по-прежнему попадают «Воспоминания» (их вставляет
  `AgentRunner`, вне карточки). Тот, у кого гарнитура владельца и его заблокированный телефон, может спросить «что ты обо мне
  помнишь». Предложение — в разделе 6.
- **Экспортированная активность**: пока «Вызов кнопкой» включён, любое приложение может послать `VOICE_COMMAND` и открыть окно
  ГОЛОС, который начнёт слушать. Пользователь видит окно; действий на блокировке нет. Так же устроены все голосовые помощники.
- **Перебивание голосом** — не реализовано (см. «Решения»).

## 6. Что нужно изменить в чужих файлах

- `app/AgentRunner.kt` (K42): для запуска с `LockedHandsFree.isActive` не подмешивать «Воспоминания» и заметку памяти в
  промпт (`memoryNote`/`policy`), а в идеале — отдельный `Source.HEADSET_LOCKED` вместо `Source.APP`, чтобы в журнале и
  возврате в чат было видно происхождение. Две строки; сейчас не правил, файл K42.
- При слиянии с K41: если `SherpaSpeechToText` будет заменён новым движком — перенести строку
  `MicRouting.preferredInput?.let { record.setPreferredDevice(it) }` в место, где открывается `AudioRecord`.
- `i18n/LangRu.kt` сгенерирован; при слиянии с K39 (тоже правит `ru.json`) — объединить `ru.json` и запустить
  `python3 tools/check_tr.py --generate`.
