# Отчёт K07 — Локальная модель (мозг на телефоне)

Ветка: `golos/k07-lokalnaya-model`. Зависимость: `com.google.ai.edge.litertlm:litertlm-android:0.20.0` (Google Maven, Apache 2.0).

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| K07-1 | `LocalModelClient` (реализация `ModelClient`) поверх движка за интерфейсом `LocalEngine`. Описания инструментов `ToolSpec` переводятся в OpenAPI-описание для LiteRT-LM (`OpenApiTool`, `automaticToolCalling = false`), ответ движка (`Message.toolCalls`) — в `InputItem.FunctionCall`. Результат инструмента уходит обратно как `Message.tool(Content.ToolResponse(имя, текст))`. Запасной разбор вызовов, записанных текстом в синтаксисе Gemma 4 (`<\|tool_call>call:имя{...}<tool_call\|>`) | `model/local/LocalModelClientTest.aRequestWithToolsComesBackAsAProjectToolCall` (+ 8 тестов в том же файле, 5 в `Gemma4ToolCallsTest`) — fake-движок, без модели. Прогон 46848382989 — success |
| K07-2 | В `model/local/*` нет сетевого кода | `model/local/LocalNoNetworkTest` — читает исходники пакета и ищет okhttp, java.net, HttpURLConnection, `URL(`, `URI(`, Socket, ktor, retrofit, http(s)://, DownloadManager, AiPackManager. Прогон 46848382989 — success |
| K07-3 | `ModelProviders.providers()` — все `AuthMode` + «Локальная модель (на телефоне)» (`LOCAL_ID = "local"`, `online = false`) | `app/LocalModelProviderTest` . Прогон 46848382989 — success |
| K07-4 | Зависимость в `libs.versions.toml` и `app/build.gradle.kts`, версия закреплена | GOLOS build 46848382989 (коммит b437099): `testDebugUnitTest assembleDebug` — success; в APK есть `liblitertlm_jni.so`, `libLiteRt.so`, `libLiteRtClGlAccelerator.so`. Итог по последнему коммиту (с этим отчётом) — в сообщении Архитектору |

## 2. Изменённые файлы

Новые:
- `app/src/main/java/com/phoneuse/model/local/LocalEngine.kt` — шов: `LocalEngine`, `LocalSession`, типы сообщений.
- `.../model/local/LocalModelClient.kt` — `LocalModelClient`, `LocalRuntime` (один движок на приложение, очередь, повторное использование разговора), фильтр разметки вызовов в потоке текста.
- `.../model/local/LocalPrompt.kt` — перевод входа агента в промпт, ужатие под окно, `LocalModelConfig`.
- `.../model/local/Gemma4ToolCalls.kt` — запасной разбор вызовов из текста.
- `.../model/local/LiteRtLmEngine.kt` — реальный движок LiteRT-LM (GPU → CPU → CPU без зрения).
- `.../model/local/LocalModelFiles.kt` — файл модели во внутреннем хранилище (копирование, проверка `LITERTLM` в заголовке, места на диске).
- `.../model/local/LocalModel.kt` — точка входа для приложения: `files()`, `client()`, `unload()`.
- `app/src/main/java/com/phoneuse/ui/settings/LocalModelScreen.kt` — экран: выбор файла (SAF), путь, GPU вкл/выкл, «Загрузить и проверить», удалить.
- Тесты: `app/src/test/java/com/phoneuse/model/local/{LocalModelClientTest,Gemma4ToolCallsTest,LocalNoNetworkTest}.kt`, `app/src/test/java/com/phoneuse/app/LocalModelProviderTest.kt`.

Изменённые: `app/ModelProviders.kt` (+16 строк), `app/build.gradle.kts` (+2), `gradle/libs.versions.toml` (+3).

## 3. Решения, принятые самостоятельно

1. **Версия 0.20.0.** Последний выпуск по README исходников (в разработке 0.21.0). Проверить Google Maven из среды нельзя; подтверждение — зелёная сборка. Kotlin проекта 2.4.21 читает метаданные библиотеки.
2. **`AuthMode` не трогал** (он в чужом `SettingsStore.kt`, а исчерпывающие `when` по нему — в чужих `ModelBackend.kt`, `SettingsScreen.kt`). Локальная модель добавлена в список поставщиков через `ModelProviders.providers()` с `mode = null`. Подключение к выбору поставщика — в п. 5.
3. **Шов `LocalEngine`** вместо прямых вызовов LiteRT-LM в клиенте — иначе тесты без нативной библиотеки невозможны.
4. **Агент шлёт весь ход каждый шаг, движок хранит состояние.** `LocalRuntime` держит открытый разговор: если история шага совпадает с тем, что в нём уже есть, отправляется только новое сообщение (кэш движка переиспользуется). Иначе разговор открывается заново из истории (полный prefill). Проверено тестами.
5. **Окно 16 384 токена** (E2B умеет 32K, но это память и время prefill). Ужатие: вывод инструмента ≤ 6 000 символов, описание инструмента ≤ 600, описание параметра ≤ 240; из скриншотов отправляется только последний; старые сообщения отбрасываются с начала. Оценка токенов грубая (3 символа = 1 токен).
6. **Сэмплирование:** topK 64, topP 0,95 (как у Google), temperature 0,6 вместо 1,0 — для вызова инструментов нужна предсказуемость. Thinking выключен (скорость).
7. **Загрузка:** GPU + зрение на GPU → CPU + зрение на GPU → CPU без зрения. Без зрения провайдер честно шлёт только дерево экрана. Переключатель «GPU» на экране — на случай падения драйвера.
8. **Файл модели** копируется в `filesDir/local_model/model.litertlm` через временный файл; проверяются расширение, заголовок `LITERTLM`, полнота копии и свободное место. В APK не вшивается, приложение его не скачивает.
9. Идея запасного разбора текста взята у PokeClaw (Apache 2.0), код написан заново, источник указан в заголовке `Gemma4ToolCalls.kt`. Код из LiteRT-LM/gallery не копировался.

## 4. Честная деградация (что провайдер не умеет)

- Нет веб-поиска, рассуждений (reasoning items), кэша промпта, учёта токенов (`usage = null`).
- Поток текста есть; разметка вызова в поток не попадает.
- Длинный контекст урезается (п. 3.5); при переполнении — `ModelException(code = "context_length_exceeded")`, разговор открывается заново.
- Ошибка загрузки модели — `ModelException(retryable = false)`; ошибка шага — `retryable = true`.

## 5. Риски и что не проверено (видно только на телефоне)

Факт: в CI проверены только компиляция, сборка APK и логика на fake-движке. Реальная модель не запускалась ни разу.

- **Работа LiteRT-LM на устройстве** — загрузка, GPU/CPU, зрение, формат вызовов Gemma 4 — не проверено. Проверка: экран «Локальная модель» → «Загрузить и проверить».
- **GPU не заработает без строки в манифесте** (п. 6). Без неё движок откатится на CPU — медленнее, но работает (гипотеза по документации LiteRT-LM).
- **Падение драйвера GPU** — нативный сбой, перехватить нельзя; приложение закроется. Обход — выключить GPU на экране.
- **Память:** в каталоге Google AI Edge Gallery для Gemma 4 E2B указан минимум 8 ГБ ОЗУ (`minDeviceMemoryInGb: 8`, контекст до 32K). На 6 ГБ вероятны выгрузка процесса системой.
- **Скорость (документация Google, developers.google.com/edge/litert-lm/models/gemma-4, Gemma 4 E2B, Samsung S26 Ultra):** CPU — prefill 557 ток/с, декод 47 ток/с, первый токен 1,8 с; GPU — prefill 3 808 ток/с, декод 52 ток/с, первый токен 0,3 с. Вывод: шаг агента с промптом ~8–10 тыс. токенов (инструкции + инструменты + экран) при полном prefill — ~2–3 с на GPU и ~15–18 с на CPU, плюс декод вызова 1–2 с. На телефонах слабее флагмана — в разы медленнее. Скриншот в режиме «всё» ломает повторное использование разговора (после вывода инструмента идёт отдельное сообщение с картинкой) → каждый шаг полный prefill. Режим «только текст» быстрее.
- **Ограничения E2B для управления телефоном (вывод/гипотеза):** модель ~2 млрд активных параметров — на многошаговых задачах она будет заметно слабее облачных моделей: путает инструменты при длинном списке, теряет план за 10+ шагов, ошибается в координатах по скриншоту, хуже держит русский/корейский в аргументах. Длинные системные инструкции OpenPhoneUse и полный набор инструментов занимают значительную часть окна 16K — **размер промпта нужно измерить на телефоне**. Реалистичная роль сейчас — короткие задачи (1–5 шагов) и офлайн-режим.
- **Сеть:** код провайдера сетевых вызовов не делает (K07-2). Само приложение сохраняет разрешение INTERNET для других поставщиков; запретить сеть нативной библиотеке на уровне кода нельзя. По документации движок читает только локальный файл.
- **Размер APK:** артефакт сборки вырос с ~33,5 МБ до ~58,4 МБ (нативные библиотеки LiteRT-LM).
- **Release-сборка (R8)** не проверялась: CI собирает debug. Возможно, понадобятся правила `-keep` для `com.google.ai.edge.litertlm.**` (JNI).
- **Чтение по пути** (`/sdcard/Download/...`) без разрешения на хранилище на Android 11+ скорее всего не сработает; основной путь — системный выбор файла.

## 6. Что изменить в чужих файлах

1. `app/SettingsStore.kt`: добавить `LOCAL` в `enum class AuthMode { …, COMPATIBLE, LOCAL }`. После этого компилятор потребует ветки в исчерпывающих `when` — в `ModelProviders.kt` (мой файл, сделаю отдельной карточкой) и чужих:
2. `app/ModelBackend.kt`: новый класс и ветка
   ```kotlin
   class Local(private val context: android.content.Context, private val screenshots: Boolean) : ModelBackend {
       override val mode get() = AuthMode.LOCAL
       override val lightModel: String? get() = null
       override fun client(options: ModelOptions, http: OkHttpClient): ModelClient =
           com.phoneuse.model.local.LocalModel.client(context, screenshots)
   }
   // в chosenBackend:
   AuthMode.LOCAL -> if (LocalModel.isInstalled(ctx)) ModelBackend.Local(ctx, screenContent.first() == ScreenContent.ALL) else null
   ```
3. `ui/settings/SettingsScreen.kt`: точка входа — одна строка в списке поставщиков/навигации, открывающая `LocalModelScreen(onBack = …)`, например
   `ValueRow(ModelProviders.localLabel(), LocalModel.files(context).installed()?.name ?: tr("Not set", "없음"), onClick = { screen = Screen.LOCAL_MODEL })`.
4. `app/src/main/AndroidManifest.xml` (не в моей карточке, нужно для GPU), внутри `<application>`:
   ```xml
   <uses-native-library android:name="libvndksupport.so" android:required="false"/>
   <uses-native-library android:name="libOpenCL.so" android:required="false"/>
   ```
5. `i18n/*`: русские строки экрана (сейчас английский/корейский через `tr()`, как во всём проекте).
6. Экран лицензий: если `aboutlibraries` не подхватит LiteRT-LM автоматически — добавить LiteRT-LM (Apache 2.0) и Gemma 4 (Apache 2.0, модель приносит пользователь).
