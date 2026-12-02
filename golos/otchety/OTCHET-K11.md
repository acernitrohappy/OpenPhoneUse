# Отчёт K11 — Менеджер локальных моделей (цикл 0.2)

Ветка: `golos/k11-menedzher-modeley` (от `golos-0.1`, b29c862). Новых зависимостей и разрешений нет.

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| K11-1 | `DeviceProfile`: память → класс «как продаётся» (7,3 ГиБ → 8 ГБ), свободное место, ABI, API → `fit()` (предупреждения) и `recommend()` (самая большая LLM, чей минимум памяти телефон выполняет; если ни одна — самая маленькая с LOW_MEMORY). 4 ГБ → E2B + LOW_MEMORY; 6 ГБ → E2B + LOW_MEMORY; 8 ГБ → E2B без предупреждений (E4B с LOW_MEMORY); 12 ГБ → E4B без предупреждений | `model/manager/DeviceProfileTest` (8 тестов: 4/6/8/12 ГБ, округление памяти, место, ABI, недоступные модели). Прогон 46885403970 — success |
| K11-2 | `ModelDownloader`: докачка через `Range` из `<id>.part`, проверка `Content-Range`, сервер без Range → файл заново; проверка места до запроса (только недостающая часть + 300 МБ); SHA-256 всего файла после загрузки, не совпало → файл удалён; отмена корутины останавливает OkHttp-вызов сразу, `discard()` удаляет часть; ручные редиректы только на Hugging Face; неверный размер → отказ | `model/manager/ModelDownloaderTest` на MockWebServer: `aBrokenDownloadResumesWhereItStopped` (обрыв посередине → второй запрос `Range: bytes=N-` → файл совпал), `aWrongSha256DeletesTheFile`, `cancellingStopsTheDownloadAndDiscardRemovesThePart`, `notEnoughSpaceRequestsNothing` (0 запросов), `theSpaceCheckCountsOnlyWhatIsStillMissing`, `aServerThatIgnoresRangeSendsTheWholeFileAgain`, `redirectsAreFollowedOnlyToAllowedSources`, `aFileOfTheWrongSizeIsRefused`, `theRequestCarriesNothingButTheAddress`. Прогон 46885403970 — success |
| K11-3 | `CatalogModel.downloadable` = есть URL, размер > 0 и SHA-256 из 64 hex. Без него: загрузчик бросает `NotDownloadable` до сети, `ModelManager.start` — `require`, воркер — `failure`, экран показывает «Пока недоступно» без кнопки «Скачать» | `ModelDownloaderTest.aModelWithoutSha256CannotBeDownloaded` (sha = null, кривой hash, обе заглушки sherpa-onnx; 0 запросов к серверу), `ModelCatalogTest.anyMissingDetailMakesAModelNotDownloadable`, `theSpeechPlaceholdersAreListedButNotDownloadable`. Прогон 46885403970 — success |
| K11-4 | `NetworkAuditTest`: хост `huggingface.co` («загрузка файлов моделей по согласию пользователя») и файл `model/manager/ModelDownloader.kt`. `check_tr.py`: 54 новых строки переведены, LangRu.kt пересобран | GOLOS build 46885403970 (f8e9151): «Russian translation check» — `MISSING Russian: 0`; `testDebugUnitTest assembleDebug` — success. Итог по коммиту с отчётом — в сообщении Архитектору |

## 2. Каталог и источники хешей

Хеш и размер взяты из API Hugging Face `api/models/<repo>/tree/<ревизия>` (поля `lfs.oid` = SHA-256, `lfs.size`), прочитано 2026-12-02 через браузер: из среды Bash хост huggingface.co закрыт прокси, WebFetch тоже не пустил. Значения сверены: дерево `main` и дерево закреплённой ревизии дали одинаковые `lfs.oid`. Размеры совпадают с `sizeInBytes` в `gallery/model_allowlists/1_0_23.json` (Google AI Edge Gallery, лежит в `sources/`). Лицензия — `cardData.license` из API модели.

| id | Назначение | Файл | Размер, байт | SHA-256 | Ревизия (URL закреплён на ней) | Лицензия | Мин. память | Источник |
|---|---|---|---|---|---|---|---|---|
| gemma-4-e2b | LLM | gemma-4-E2B-it.litertlm | 2 588 147 712 | 181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c | litert-community/gemma-4-E2B-it-litert-lm @ 2e12bfd869b2962984f97a1f2a26807316d534cc | Apache-2.0 | 8 ГБ (Gallery `minDeviceMemoryInGb`) | HF API tree (lfs.oid, lfs.size) |
| gemma-4-e4b | LLM | gemma-4-E4B-it.litertlm | 3 659 530 240 | 0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0 | litert-community/gemma-4-E4B-it-litert-lm @ f254b5ba6e36f7d89cc7892e268e9877bc20f0a0 | Apache-2.0 | 12 ГБ (Gallery) | HF API tree (lfs.oid, lfs.size) |
| sherpa-stt-ru | Распознавание речи | — | null | **null — заполнить по отчёту K10** | — | — | — | K10 ещё не сдан (в ветке k10 нет изменений) |
| sherpa-tts-ru | Голос | — | null | **null — заполнить по отчёту K10** | — | — | — | то же |

Для каждой sherpa-onnx модели нужно заполнить: имя файла (или архива), URL на закреплённую ревизию, размер, SHA-256, лицензию. Если модель приходит архивом `.tar.bz2`, нужна ещё распаковка после проверки (сейчас её нет).

## 3. Изменённые файлы

Новые:
- `app/src/main/java/com/phoneuse/model/manager/ModelCatalog.kt` — `CatalogModel`, `ModelPurpose`, каталог.
- `.../model/manager/DeviceProfile.kt` — профиль телефона, `fit()`, `recommend()`, `read(context)`.
- `.../model/manager/ModelDownloader.kt` — загрузка, докачка, проверка места, SHA-256, допустимые источники, клиент без cookies/редиректов.
- `.../model/manager/ModelStatus.kt` — статусы для экрана (чистая логика), `ProgressSteps` (шаги по 10 %).
- `.../model/manager/ModelManager.kt` — WorkManager-задача на модель (`ModelDownloadWorker`), отмена, удаление, подключение LLM.
- `app/src/main/java/com/phoneuse/ui/settings/ModelManagerScreen.kt` — экран.
- Тесты: `app/src/test/java/com/phoneuse/model/manager/{DeviceProfileTest,ModelDownloaderTest,ModelCatalogTest,ModelStatusTest}.kt`.

Изменённые:
- `ui/settings/LocalModelScreen.kt` — кнопка «Скачать модель» (первая), «Выбрать файл» стала второй, текст экрана, название модели из каталога.
- `ui/settings/SettingsScreen.kt` — только точка входа: строка «Скачать модель» под «Локальная модель» и открытие экрана.
- `privacy/NetworkAuditTest.kt` — только два списка (хост, файл).
- `tools/i18n/ru.json` (+54 ключа, старый текст LocalModelScreen удалён), `i18n/LangRu.kt` (сгенерирован `check_tr.py --generate`).

## 4. Решения, принятые самостоятельно

1. **WorkManager, а не сервис переднего плана.** Не нужно новое разрешение: dataSync-сервису на Android 14+ нужны `FOREGROUND_SERVICE` и `FOREGROUND_SERVICE_DATA_SYNC`, а манифест не мой. WorkManager сам ждёт Wi-Fi (`UNMETERED` по умолчанию, `CONNECTED` если пользователь разрешил мобильный интернет), переживает перезагрузку и смерть процесса, повторяет с экспоненциальной паузой (до 8 попыток). Цена: система останавливает фоновую задачу примерно через 10 минут; загрузка продолжается с `.part` в следующем запуске, так что 2,6 ГБ могут прийти за несколько заходов.
2. **URL закреплён на коммите**, а не на `main`. Иначе обновление файла в репозитории (в Gallery уже упомянута новая ревизия E2B с MTP) сломает проверку SHA-256 у всех пользователей.
3. **Редиректы — вручную, только на `huggingface.co`, `*.huggingface.co`, `hf.co`, `*.hf.co`, только HTTPS.** Запрос на другой адрес не уходит совсем. В исходниках только `huggingface.co`; CDN-адрес из редиректа в коде не записан (аудит-тест смотрит исходники).
4. **Что уходит в сеть:** GET по адресу файла, `Range` при докачке, `Accept-Encoding: identity`, стандартный User-Agent OkHttp. Без cookies, кэша, перехватчиков и авторизации. Клиент строится из `AppGraph.http` (общий пул), без ограничения общего времени вызова (180 с не хватит на гигабайты), до 60 с тишины.
5. **Подключение LLM — переносом, а не копированием.** Проверенный файл переименовывается в `LocalModel.files().modelFile` (та же файловая система filesDir). Копия через `LocalModelFiles.install()` требовала бы второй 2,6 ГБ на диске. Сначала `LocalModel.unload()` и `files.remove()`, затем перенос. Какая модель из каталога подключена, записано в `filesDir/model_downloads/installed.properties`.
6. **Рекомендация:** при 12 ГБ+ — E4B (минимум Gallery), E2B остаётся как «быстрее». Меньше 8 ГБ — E2B с предупреждением «может работать медленно или не запуститься». Предупреждения (память, место, ABI) не запрещают загрузку: решает пользователь. Запрет только один — нет SHA-256.
7. **Память «как продаётся»:** `totalMem` округляется вверх до ближайшего из 4/6/8/12/16… ГБ. Иначе 8-гигабайтный телефон (Android показывает ~7,3 ГиБ) получил бы предупреждение.
8. **TalkBack:** статусная строка карточки — `liveRegion = Polite`. Во время загрузки она меняется только на смене фазы и на каждые 10 % (`ProgressSteps`), так что TalkBack читает «Скачивается Gemma 4 E2B: 40%» без потока. Полоса прогресса скрыта от TalkBack (`clearAndSetSemantics`), чтобы не дублировать. У кнопок описание с названием модели («Скачать Gemma 4 E2B, 2.59 GB», «Отменить загрузку Gemma 4 E2B»), заголовки помечены `heading()`.
9. **Отмена** удаляет скачанную часть. Остановка системой (лимит 10 минут, пропал Wi-Fi) часть сохраняет. Различаются по файлу-метке `<id>.cancelled`.
10. ABI для LiteRT-LM указан `arm64-v8a`. Список ABI в AAR проверить не удалось (артефакт APK из среды не скачивается); на x86_64 будет предупреждение, но не запрет.

## 5. Риски и что не проверено (видно только на телефоне)

Факт: в CI проверены компиляция, сборка APK и логика (загрузчик — на подставном HTTP-сервере). Реальная загрузка с Hugging Face не запускалась ни разу.

- **Редирект Hugging Face.** Предположение: `resolve/<rev>/<file>` отвечает 302 на подписанный адрес под `hf.co` (Xet/CDN). Если HF поменяет CDN на другой домен, загрузка остановится с «неожиданный адрес». Проверка: скачать E2B на телефоне; лечится одной строкой в `isModelSource`.
- **Докачка через CDN** (Range на подписанном адресе после повторного редиректа) — проверена только на подставном сервере.
- **Лимит фоновой задачи ~10 минут.** Перезапуск и докачка между заходами логически верны, но на телефоне не проверены. На медленном Wi-Fi или при агрессивной экономии батареи (Samsung, Xiaomi) пауза между заходами может быть долгой. Улучшение на 0.3 — foreground-задача (п. 6).
- **Время проверки SHA-256** для 2,6–3,7 ГБ на телефоне — оценочно десятки секунд (фаза «Проверка файла N%»).
- **TalkBack:** как именно озвучиваются live region и описания кнопок — проверить на телефоне.
- **E4B через LiteRT-LM** в этом приложении не запускался. В списке поставщиков модель по-прежнему называется `gemma-4-E2B-it` (`ModelProviders.LOCAL_MODEL`, чужой файл), даже если подключена E4B.
- **Настройки после загрузки** показывают имя файла `model.litertlm`: имя модели хранится в приватных метаданных `LocalModelFiles` (п. 6). Экран «Локальная модель» показывает название из каталога.
- Свободное место считается через `usableSpace` filesDir. Пока качается новая модель, старая остаётся на диске до замены, поэтому нужно место на целый новый файл.

## 6. Что нужно изменить в чужих файлах

1. `model/local/LocalModelFiles.kt` (K07): добавить `fun adopt(file: File, name: String): Info` — перенос проверенного файла с записью имени в `model.properties`. Тогда `ModelManager.connect` вызовет его вместо `remove()` + `renameTo`, и в Настройках будет «gemma-4-E2B-it.litertlm», а не «model.litertlm».
2. `AndroidManifest.xml` (по желанию, 0.3): `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` и `<service android:name="androidx.work.impl.foreground.SystemForegroundService" android:foregroundServiceType="dataSync" tools:node="merge"/>`. Тогда воркер вызовет `setForeground()` с уведомлением о загрузке, и лимит в 10 минут уйдёт.
3. `app/ModelProviders.kt`: название локальной модели брать из `ModelManager.installedLlm()` (E2B/E4B), а не из константы.
4. K10: заполнить записи `SPEECH_TO_TEXT_RU` / `TEXT_TO_SPEECH_RU` в `ModelCatalog.kt` (п. 2). Если это архив, добавить распаковку после проверки.
