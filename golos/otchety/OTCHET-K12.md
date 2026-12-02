# Отчёт K12 — Связка цикла 0.2

Ветка: `golos/k12-svyazka-02` (от `golos-0.2`, 98fad17). Новая библиотека: Apache Commons Compress 1.28.0 (Apache-2.0, Maven Central).

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| K12-1 распаковщик | `model/manager/ModelUnpacker.kt`. Порядок: SHA-256 архива → проверка места → распаковка во временную папку `.<имя>.unpacking` рядом с целевой → проверка, что все нужные файлы есть и не пустые → замена целевой папки целиком → удаление архива. Каждое имя в архиве проверяется **до** записи. Отказ для всего архива: абсолютный путь (`/x`, `\x`, `C:x`), шаг `..`, обратная косая черта, NUL, ссылка (symlink/hardlink), устройство, FIFO. Пишутся только файлы из списка модели, из верхней папки архива, под своим именем. Плюс проверка канонического пути и потолок объёма (`unpackedBytes`). При любом отказе временная папка удаляется | `ModelUnpackerTest` (12 тестов): архив Vosk → `files/voice_models/stt/ru/` ровно с 4 нужными файлами, README/bpe.model/test_wavs не взяты, архив удалён, папку читает `LocalVoiceModels.stt`; `../evil` (в конце и в начале архива) → `bad_archive`, папки модели нет, файлов нет, временной папки нет; `/tmp/evil`, `C:/evil`, `a\..\evil` → то же; symlink → отказ; неверный SHA-256 → `checksum`, ничего не записано, архив удалён; нет или пустой нужный файл → отказ; больше заявленного объёма → отказ; не tar.bz2 → отказ; мало места → отказ, архив сохранён; новая модель заменяет старую папку целиком. Архивы для тестов собираются вручную (заголовки ustar), чтобы имена `../` и `/` не «чистила» библиотека. Прогон №34 (46898914575) — **success** |
| K12-2 каталог | В `ModelCatalog`: `STT_VOSK_RU` (основная), `STT_TONE_RU` (альтернатива), `TTS_SUPERTONIC` (голос). У каждой: URL релиза GitHub, размер архива в байтах, SHA-256, лицензия, `ArchiveContents` (папка, нужные файлы, объём после распаковки). У Supertonic: `licenseRestricted = true` и `licenseUrl` | `ModelCatalogTest`: `theVoiceModelsHaveEveryDetail` (URL по шаблону релиза, размер, хеш = хеши K10, лицензия, источник проходит `isModelSource`), `onlySupertonicHasALicenseWithRestrictions` (OpenRAIL-M + ссылка; у остальных Apache-2.0 без признака), `theVoiceModelsUnpackWhereTheVoiceEnginesLook` (папки и списки файлов совпадают с `LocalVoiceModels`) |
| K12-3 «Только локальный голос» | `SettingsStore.localVoiceOnly` (по умолчанию `false`), переключатель в «Экран и голос». `VoiceEngines(root, localOnly)`: новые `listening()`/`speaking()` при включённой настройке никогда не дают `Choice.System`: либо локальная модель, либо `null`. Есть `needsModelMessage()` — фраза «скачайте голосовую модель». **Ограничение:** вызывающие файлы K10 (`VoiceRecognizer`, `ReadAloud`, `AndroidConfirmVoice`, `VoiceInput`) по-прежнему вызывают старые `forListening`/`forSpeaking`. Пока их не переключить (п. 5), на телефоне настройка сохраняется, но системный распознаватель ещё используется | `LocalVoiceOnlyTest` (5 тестов): включено + нет модели → `listening` = null для ru и en, `speaking` = null; есть модель → Local, для других языков null; сломанная модель не возвращает системный; выключено → System, как раньше; включение действует сразу. `LocalVoiceOnlySettingTest`: по умолчанию выключено, сохраняется |
| K12-4 Recipient | Точное совпадение больше не выигрывает, если есть контакты, имя которых начинается с того же **слова** («Мама» и «Мама Оля»). Тогда модель получает оба номера и указание спросить через `ask_user`. «Папа» и «Папаша Иван» — разные слова, поэтому звонок идёт «Папе». «민» против «김민수» — как раньше | `RecipientTest.anExactNameWithAnotherOfTheSameFirstWordIsAsked` + прежние тесты, включая `anExactNameWinsOverPartialMatches`, без изменений |
| K12-5 аудит, перевод, сборка | `NetworkAuditTest.hosts`: добавлен `github.com`. CDN GitHub в исходниках записан только как имя хоста, без URL, поэтому аудит его не находит (так же сделано для `hf.co` в K11). `check_tr.py`: 16 новых строк переведены, `LangRu.kt` сгенерирован | `check_tr.py`: `MISSING Russian: 0`. Прогоны: №32 — 1820 тестов, 1 упал (ожидаемо: закрепление `ToolSpecsPinTest`); №33 — проба нового хеша; №34 (46898914575) — **success**: 1820 тестов, 0 упало, `NetworkAuditTest` зелёный. Итог по коммиту с этим отчётом — в сообщении Архитектору |

Хвосты:
- **K11, adopt.** `LocalModelFiles.adopt(file, name)`: перенос проверенного файла (без копии) и запись имени в `model.properties`. Файл, который не начинается с `LITERTLM`, не трогается. `ModelManager.connect` теперь вызывает его, и в Настройках видно `gemma-4-E4B-it.litertlm`, а не `model.litertlm`. Тест: `LocalModelFilesAdoptTest` (3 теста).
- **K11, имя модели.** `ModelProviders.localModel()`: подключённая модель каталога (E2B или E4B) по имени файла, иначе `gemma-4-E2B-it`. Через неё работают `defaultModel`, `presets`, `listModels`, `chosenModel` для LOCAL. Старый выбор из настроек для LOCAL не учитывается: модель определяется файлом. Хук заполняет `SettingsStore(context)`. Тест: `LocalModelNameTest` (3 теста).
- **K09, call.** Описание: «Place a phone call. The user always confirms on a card that names the contact and the number. The call screen then takes over: finish with stay_in_app=true.» `FULL_HASH` в `ToolSpecsPinTest` обновлён на `393ea504…ecab08`. Значение взято из CI временным тестом-пробой (имя параметризованного теста попадает в журнал). Проба удалена в следующем коммите.
- **Экран лицензий.** `Licenses.BUNDLED` — вручную добавлена запись «sherpa-onnx 2.0.3, k2-fsa, Apache-2.0». `Licenses.parse` добавляет её к списку AboutLibraries, если плагин её не дал. Текст Apache берётся из того же JSON, а если его там нет — показывается название лицензии. Тест сверяет версию с `sherpaOnnx` в `libs.versions.toml`. Commons Compress и её зависимости AboutLibraries видит сам: это Maven-зависимости.

## 2. Изменённые файлы

Новые: `model/manager/ModelUnpacker.kt`. Тесты: `model/manager/ModelUnpackerTest.kt`, `voice/LocalVoiceOnlyTest.kt`, `app/LocalVoiceOnlySettingTest.kt`, `app/LocalModelNameTest.kt`, `model/local/LocalModelFilesAdoptTest.kt`.

Изменённые: `model/manager/{ModelCatalog,ModelDownloader,ModelManager}.kt`, `ui/settings/{ModelManagerScreen,SettingsScreen,Licenses}.kt`, `app/{SettingsStore,ModelProviders}.kt`, `model/local/LocalModelFiles.kt`, `agent/PhoneToolSpecs.kt`, `phone/Recipient.kt`, `voice/VoiceEngines.kt`, `i18n/LangRu.kt` (сгенерирован), `tools/i18n/ru.json`, `app/build.gradle.kts` (одна строка — зависимость), `gradle/libs.versions.toml`. Тесты: `ModelCatalogTest`, `ModelDownloaderTest`, `DeviceProfileTest`, `RecipientTest`, `NetworkAuditTest`, `LicensesTest`, `ToolSpecsPinTest`.

## 3. Решения, принятые самостоятельно

1. **Хеши и размеры.** SHA-256 взяты из отчёта K10 (полные). Я ещё раз скачал все три архива с GitHub и посчитал `sha256sum` — совпали. Размеры в байтах — из скачанных файлов: Vosk 24 110 855, T-one 128 468 156, Supertonic 128 774 318. Объём после распаковки посчитан по `tar -tv`: 28 572 945 / 144 194 457 / 145 296 838 байт.
2. **Перенаправления GitHub — реальные.** `github.com/.../releases/download/...` отвечает `302` на `release-assets.githubusercontent.com` (проверено 02.12.2026). Разрешены: `github.com` только с путём `/k2-fsa/sherpa-onnx/releases/download/`, `release-assets.githubusercontent.com` и `objects.githubusercontent.com` (старый адрес GitHub). Остальное на GitHub (`raw.githubusercontent.com`, чужие репозитории, `archive/`) не пропускается. Всё только по HTTPS.
3. **Commons Compress 1.28.0** (последний выпуск, 29.07.2025), закреплён в `libs.versions.toml`. Лицензия Apache-2.0. По POM тянет `commons-io` 2.20.0, `commons-lang3` 3.18.0 и `commons-codec` 1.19.0 — все Apache-2.0. Своего bzip2-декодера не писал: это ненадёжно. Распаковка — только `TarArchiveInputStream` + `BZip2CompressorInputStream`, без её API для работы с файлами. Debug APK в прогоне №34 — 116 646 897 байт (в K10 было 115 211 010, то есть +1,4 МБ без R8).
4. **SHA-256 проверяется дважды:** загрузчиком после скачивания и распаковщиком перед распаковкой. Так защищён и архив, оставшийся на диске от прерванной попытки: при сбое диска (IOException) архив сохраняется, и следующая попытка распаковывает его без повторной загрузки. Цена — ещё 1–2 с хеширования на телефоне.
5. **Две модели распознавания делят папку `stt/ru/`.** Установка T-one заменяет Vosk, и наоборот: один распознаватель на язык (так устроен K10). Диалог предупреждает об этом. Готовой считается та модель, чьи файлы лежат в папке; «Удалить» убирает папку только у неё.
6. **Ссылка на текст лицензии** `huggingface.co/Supertone/supertonic-3/blob/main/LICENSE` взята из README в архиве Supertonic («The accompanying model is released under the OpenRAIL-M License»). Ссылка открывается в браузере, приложение её не загружает. Подтверждение лицензии галочкой не добавлял: карточка требует только название, пояснение и ссылку.
7. **«Только локальный голос» блокирует и голос, и распознавание** (так предлагал K10: `false` в `canSpeak`). Если настройка ещё не прочитана и прочитать её нельзя, считается, что она включена: безопасная сторона. Первое чтение — одно синхронное чтение DataStore с ограничением 1 с, дальше значение обновляется подпиской.
8. **Размеры меньше 1 ГБ** на экране моделей показываются в МБ («24 MB» вместо «0.02 GB»).

## 4. Риски и что не проверено

- **Главное: «Только локальный голос» пока не работает на телефоне** (п. 5, пункт 1). Решение принимается в `VoiceEngines`, но вызывающие его файлы K10 не из моей карточки. Пока их не переключат, системный распознаватель используется и при включённой настройке. **До выпуска нужно либо доделать п. 5, либо скрыть переключатель.**
- Реальная загрузка с GitHub на телефоне не проверена. Проверены адреса и перенаправление (curl из этой среды), загрузчик — на подставном сервере. Докачка через `Range` по подписанному адресу GitHub — только логически: подписанный адрес живёт ограниченное время, но при каждой новой попытке загрузка начинается с `github.com`.
- Скорость распаковки bzip2 на телефоне: 145 МБ — оценочно 10–30 с, фаза показывается как «Проверка файла 100%». Отдельной фазы «Распаковка» нет.
- Commons Compress на Android: вызываются только потоковые классы (без `java.nio.file`, minSdk 30). Release-сборка с R8 не проверялась (CI собирает только debug).
- Если загруженная модель sherpa держится в памяти (`SherpaModels`), её замена или удаление начнут действовать только с новой загрузки движка.

## 5. Что нужно изменить в чужих файлах

1. **Довести «Только локальный голос» до телефона** (файлы K10, не мои):
   - `voice/VoiceRecognizer.kt`: в `start()` вместо `engines.forListening(tag)` вызвать `engines.listening(tag)`; при `null` — `emit(VoiceEvent.Failed(VoiceError.NEEDS_MODEL))` и выход. `engine`: при `engines.onlyLocal` и без локальной модели не возвращать `systemEngine`/`Dialog`, чтобы `VoiceInput` не открывал системный диалог. Подходит `VoiceEngine.Local`, тогда сообщение покажет `start()`.
   - `voice/VoiceState.kt`: новый `VoiceError.NEEDS_MODEL` с текстом `VoiceEngines.needsModelMessage()` (перевод уже есть в ru.json).
   - `voice/SherpaSpeechToText.kt`, `voice/SherpaTextToSpeech.kt`: при `onlyLocal` без резервного системного движка; если модель не загрузилась — ошибка, а не системный распознаватель.
   - `app/ReadAloud.kt`: `engines.speaking(tag)`; при `null` не читать вслух, `canSpeak` → `false`.
   - `voice/AndroidConfirmVoice.kt`: `system = !engines.onlyLocal && detectEngine(...) != Dialog`.
   - `ui/voice/VoiceInput.kt`: при `onlyLocal` не открывать системный диалог распознавания.
2. По желанию, `voice/VoiceEngines.create()`: после этого можно убрать резервный системный движок при `onlyLocal`. Но тип `T` создают вызывающие, поэтому без п. 1 это не сделать.

## 6. Прогоны GOLOS build

| № | Коммит | Итог |
|---|---|---|
| 32 | d0d3d3a | failure: 1820 тестов, 1 упал — `ToolSpecsPinTest.fullToolListIsPinned`, ожидаемо (описание `call` изменилось) |
| 33 | d186127 | failure (проба): тест-проба вывел новый хеш `393ea504…ecab08`, упали проба и закрепление |
| 34 | 1cf00a2 | **success**: «Russian translation check» — `MISSING Russian: 0`; `Unit tests: 1820 total, 0 failed, 1 skipped (212 classes)`; BUILD SUCCESSFUL (debug APK) |
