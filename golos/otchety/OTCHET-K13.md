# OTCHET-K13 — «Только локальный голос» до микрофона и динамика

Ветка: `golos/k13-lokalnyy-golos` (от golos-0.2). Сделан раздел 5, пункт 1 OTCHET-K12 и пункт 2 (резервный системный движок убран в `VoiceEngines.create`).

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| K13-1: настройка вкл., моделей нет → `NEEDS_MODEL`, системный распознаватель не создаётся | `VoiceRecognizer.start()` получает распознаватель через новый `RecognizerSlot`. Тот спрашивает `engines.listening(tag)`; при `null` возвращает `NEEDS_MODEL`, а фабрику `system` не вызывает и наличие системного распознавателя не проверяет. `VoiceRecognizer.engine` при включённой настройке возвращает `Local`, поэтому системный диалог не открывается. Сообщение — `VoiceError.NEEDS_MODEL.message` = `VoiceEngines.needsModelMessage()` | `OnlyLocalVoiceRecognitionTest`: `K13-1 without a model…` (счётчики `systemMade = 0`, `systemAsked = 0`), `K13-1 the mic does not offer…`; прогон №38 — success |
| K13-2: настройка вкл., моделей нет → `ReadAloud.canSpeak` = false, системный TTS не создаётся | Выбор голоса в `ReadAloud` вынесен в `ReadAloudVoices` (фабрики передаются снаружи). Голос берётся из `engines.speaking(tag)`; при `null` ничего не читается и `canSpeak` = false. `ReadAloud.canSpeak/speak/speakAndWait` вызывают его | `ReadAloudOnlyLocalTest`: `K13-2 without a local voice…` (canSpeak/speakAndWait = false, `systemMade = 0`), а также тест с грузинским языком: голоса нет, на системный не переходит; №38 — success |
| K13-3: модель не загрузилась → ошибка, без отката на системный движок | `VoiceEngines.create` при включённой настройке не вызывает `system()` и возвращает `null`. `SherpaSpeechToText` и `SherpaTextToSpeech` получают `fallback = null`. Если модель падает в рабочем потоке, распознавание завершается `NEEDS_MODEL`, а чтение — `false`/тишиной | `OnlyLocalVoiceRecognitionTest`: `K13-3 a local model that does not load…`, `K13-3 a model that fails on its own thread…`; `ReadAloudOnlyLocalTest`: два теста `K13-3`; №38 — success |
| K13-4: голосовое подтверждение без моделей не засчитывает «нет» само | `AndroidConfirmVoice.canHear`: системный распознаватель не учитывается и даже не ищется → `language()` = null → решают кнопки. Если прослушивание всё же кончилось `NEEDS_MODEL`, `listen()` бросает `VoiceUnavailableException`. `VoiceConfirmGate` (не менялся) ловит его и ждёт нажатия, «нет» не засчитывается | `OnlyLocalVoiceConfirmTest`: 5 тестов, среди них `a listen that finds no model leaves the card waiting instead of counting no`; №38 — success |
| K13-5: настройка выкл. → как раньше; `check_tr` 0; сборка зелёная | При выключенной настройке выбор и откат на системный движок прежние. Старые тесты зелёные, кроме одного изменённого (см. п. 3). Есть отдельные тесты `K13-5 off…` | №38 (b432940): «Russian translation check» `MISSING Russian: 0`; `Unit tests: 1845 total, 0 failed, 1 skipped (216 classes)`; BUILD SUCCESSFUL (debug APK) |

Прогоны: №37 (dbe51b1) — failure: 1 из 1845, `VoiceStateTest.everyErrorHasAShortKoreanMessage` (длина сообщения NEEDS_MODEL); №38 (b432940) — **success**.

## 2. Изменённые файлы

- `voice/VoiceEngines.kt` — `create(): T?`; при включённой настройке `system()` не вызывается ни для `Choice.System`, ни после сбоя локальной модели.
- `voice/VoiceState.kt` — `VoiceError.NEEDS_MODEL` с текстом `VoiceEngines.needsModelMessage()`.
- `voice/VoiceRecognizer.kt` — новый `RecognizerSlot` (кэш распознавателя по выбору и состоянию настройки); `engine` теперь вычисляется при каждом обращении, а не один раз; новые `needsModel` и `engineFor(...)`.
- `voice/SherpaSpeechToText.kt` — `fallback` может быть null; внутренний конструктор с `load`/`onMain` для тестов; `Log.w` обёрнут в `runCatching`.
- `voice/SherpaTextToSpeech.kt` — `fallback` может быть null; параметр `load` (по умолчанию `SherpaModels::tts`); `Handler` создаётся лениво; `Log.w` обёрнут в `runCatching`.
- `app/ReadAloud.kt` — `ReadAloudVoices` (выбор и кэш голосов); `ReadAloud` делегирует ему.
- `voice/AndroidConfirmVoice.kt` — `canHear(...)`, `heardAfter(...)`, `VoiceUnavailableException`.
- `ui/voice/VoiceInput.kt` — `opensSystemDialog(engine, onlyLocal)`. Если моделей нет совсем, сразу показывается `NEEDS_MODEL`, без запроса микрофона. Сообщение произносится через `ReadAloud`, то есть только локальным голосом. На экране оно держится 8 с вместо 2,6.
- Тесты: новые `voice/OnlyLocalVoiceRecognitionTest.kt`, `voice/OnlyLocalVoiceConfirmTest.kt`, `app/ReadAloudOnlyLocalTest.kt`, `ui/voice/VoiceInputOnlyLocalTest.kt`; изменён `voice/VoiceStateTest.kt`.
- Новых строк `tr()` нет, поэтому `ru.json` и `LangRu.kt` не менялись.

## 3. Решения, принятые самостоятельно

- **Тестируемые части вынесены из Android-классов** (`RecognizerSlot`, `ReadAloudVoices`, внедряемые `load`/`onMain`). Robolectric в проекте нет, а `Context`, `Handler` и `Log` в JVM-тестах — заглушки. Поэтому K13-2 проверяет `ReadAloudVoices.canSpeak`, именно его вызывает `ReadAloud.canSpeak`.
- **`VoiceStateTest.everyErrorHasAShortKoreanMessage` изменён.** Тест требует, чтобы сообщение было короче 40 символов. Карточка же требует для NEEDS_MODEL длинный текст K12 (он объясняет, где скачать модель). Поэтому NEEDS_MODEL исключён из проверки длины, а тест теперь проверяет, что сообщение совпадает с `needsModelMessage()`.
- **Ошибка при отсутствии модели показывается через `fail()`, то есть Start→Failed.** Поэтому она видна, даже когда микрофон ещё не был включён. Для `UNAVAILABLE` оставлено прежнее поведение (`emit(Failed)` в состоянии IDLE ничего не показывает) — см. риски.
- **Сломанная модель при включённой настройке тоже даёт `NEEDS_MODEL`**: модель помечена неисправной, и пользователю нужно скачать её заново.
- **Кэш распознавателя и голоса учитывает состояние настройки.** Иначе созданный до включения настройки Sherpa-движок с системным запасным мог бы остаться в кэше.
- **В голосовом подтверждении «модели нет» передаётся исключением.** Существующий `VoiceConfirmGate` превращает любое исключение в «решают кнопки», поэтому чужой файл не менялся.

## 4. Риски и непроверенное

- На телефоне не проверялось: включить «Только локальный голос» без моделей → нажать на микрофон → сообщение на экране (TalkBack читает его как polite live region), системный диалог Google не открывается. Затем скачать модель → распознавание локальное. Отдельно стоит проверить, что «Читать вслух» и подтверждение молчат и не будят Google TTS.
- `VoiceRecognizer.engine` теперь при каждом нажатии на микрофон перечисляет файлы папки `voice_models/stt` в главном потоке. Папка маленькая, но на медленной памяти это стоит проверить.
- Чтение вслух из меню чата (`ui/chat/MessageList.kt`) и автоматическое чтение (`app/AgentRunner.kt`) при включённой настройке без голоса просто ничего не делают, пользователь об этом не узнаёт (см. п. 5).
- Найдено, не исправлено (поведение при выключенной настройке оставлено прежним): в `VoiceRecognizer.start` ошибка `UNAVAILABLE` (нет системного распознавателя) в состоянии IDLE не показывается. Голосовое подтверждение в этом случае ждёт до 15 с.

## 5. Что нужно в чужих файлах

1. `ui/chat/MessageList.kt` (пункт «Читать вслух»): при включённой настройке и `ReadAloud.canSpeak(...) == false` показывать `VoiceEngines.needsModelMessage()`, а не молчать.
2. `app/AgentRunner.kt` (автоматическое чтение ответа): то же, но достаточно одного раза за сеанс, чтобы сообщение не повторялось после каждого ответа.
3. По желанию, `voice/VoiceConfirmGate.kt`: явно указать в KDoc, что `VoiceUnavailableException` из `listen()` означает «решают кнопки». Сейчас это работает через общий перехват исключений.
