# Отчёт K25 — собственная идентичность ГОЛОС

Ветка `golos/k25-identichnost` (от `golos-0.3`). Прогон GOLOS build **#78** (id 46978536369) на коммите `20c272b` — **success**:
`Unit tests: 1951 total, 0 failed, 1 skipped (238 classes)`, check_tr.py зелёный, debug APK собран.
Прогон #76 (id 46977190513, `7bafeea`) упал на моём же новом тесте `IdentityTest` (неверно искал корень репозитория) — исправлено в `20c272b`.

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| К1. applicationId в APK = com.golosai.app | `app/build.gradle.kts`: `applicationId = "com.golosai.app"`, `versionCode = 40`, `versionName = "0.4.0"`; namespace и пакеты Kotlin остались `com.phoneuse`. В `golos-build.yml` добавлен шаг **APK identity** (`aapt2 dump badging` по собранному APK; шаг падает, если пакет/версия не те). Без шага доказать нельзя: Gradle applicationId в журнал не пишет. | Прогон #78, шаг APK identity: `package: name='com.golosai.app' versionCode='40' versionName='0.4.0' …`, `application-label:'GOLOS'`, `application-label-ru:'ГОЛОС'`, `application-label-ko:'GOLOS'`. Тест `IdentityTest.applicationIdAndVersion` (BuildConfig). |
| К2. Нет видимых «OpenPhoneUse» в ресурсах, кроме авторства | `app_name`: GOLOS (по умолчанию), ГОЛОС (ru), GOLOS (ko); `translatable="false"` снят. `accessibility_service_description`, `widget_memory_description` → GOLOS/ГОЛОС во всех трёх языках. Метка службы спец. возможностей в манифесте = `@string/app_name` → «ГОЛОС». `tools/i18n/ru.json`: 8 значений → ГОЛОС; строка экрана лицензий стала уведомлением об авторстве «ГОЛОС основан на OpenPhoneUse (MIT), © авторы OpenPhoneUse. …». `LangRu.kt` перегенерирован (`check_tr.py --generate`). LICENSE не тронут. | `git grep -n OpenPhoneUse -- 'app/src/main/res/values*/strings.xml' app/src/main/AndroidManifest.xml` → только XML-комментарий в `values/strings.xml:3` (не виден пользователю). `grep OpenPhoneUse` по значениям ru.json → только строка 698 (уведомление об авторстве). Тест `IdentityTest.noOldNameInVisibleResources`, `nameOnScreen`. |
| К3. Тесты и check_tr зелёные; e2e на новом appId | Maestro yaml (24 файла: `appId: com.golosai.app`), `agent_e2e.py`, `run_agent.sh`, `run_emulator.sh`, `require_emulator.sh`, `check_a11y.py` (`--package` по умолчанию), `check_permissions.py`, `safe_adb.py` (белый список собирается из `PKG` через `re.escape`), `run_phone.py`, `test_checks.py`, `bench/run.py` (`SERVICE` из `PKG`), `bench/suites/v2.json`. В workflow-файлах appId не зашит. | Прогон #78 зелёный. `python3 -m unittest test_checks` локально: 21 OK (в Actions он запускается только в golos-emulator.yml, на этой ветке не стартует). `git grep -n com.phoneuse -- golos bench` → остались только имена классов (`com.phoneuse.service.PhoneUseAccessibilityService`, `com.phoneuse.e2e.E2eReceiver`) и имена broadcast-действий (`com.phoneuse.DEBUG_*`) — это константы в Kotlin-коде, к applicationId не относятся и не меняются. Тест `IdentityTest.testScriptsAddressTheNewId`. |
| К4. PODPIS.md, нет секретов | `golos/PODPIS.md`: keytool (alias golos, PKCS12, RSA 4096) для Windows, где хранить, 2 резервные копии, keystore.properties, base64 через PowerShell, 4 секрета GitHub, отпечаток SHA-256, предупреждение о потере ключа. | `git ls-files` — нет `.jks/.keystore/.p12/keystore.properties/.env`; поиск приватных ключей и паролей пуст. Тест `IdentityTest.signingDocumentHasNoSecrets` (документ на месте, все 4 имени секретов, ни одного файла ключа в дереве). |

Иконка (п. 3 карточки): своя adaptive icon — векторы `drawable/ic_launcher_background.xml` (#0E1A2B), `ic_launcher_foreground.xml` (пять скруглённых столбиков звуковой волны в тонком кольце, #3DDC97, в пределах безопасной зоны 66dp), `ic_launcher_monochrome.xml` (themed icon Android 13). PNG оригинала (`drawable-nodpi`, `drawable-night-nodpi`) удалены. Значок уведомлений `ic_stat_phoneuse.xml` перерисован тем же знаком (имя файла сохранено, чтобы не трогать Notifier). Тест `IdentityTest.launcherIconIsOurOwnVector`.

## 2. Изменённые файлы

- `app/build.gradle.kts`; `.github/workflows/golos-build.yml` (шаг APK identity).
- Ресурсы: `res/values{,-ru,-ko}/strings.xml`; `res/drawable/ic_launcher_{background,foreground,monochrome}.xml`, `ic_stat_phoneuse.xml`; удалены 4 PNG.
- `tools/i18n/ru.json`, `app/src/main/java/com/phoneuse/i18n/LangRu.kt` (генерация).
- Вне явного списка карточки, но обязательно для п. 1 (см. решения): `agent/RiskJudge.kt`, `agent/AgentLoop.kt`, `privacy/CloudScreenGuard.kt`, `service/AccessibilityTreeReader.kt`, `service/IdleWaiter.kt`, `routine/RoutineEngine.kt` — константа «свой пакет» `"com.phoneuse"` → `BuildConfig.APPLICATION_ID`.
- Тесты: новый `app/src/test/java/com/phoneuse/IdentityTest.kt`; обновлены `RiskJudgeTest`, `CloudScreenGuardTest`, `IdleWaiterTest`, `OpenUriPolicyTest`, `VoiceStateTest` (пакет приложения в данных теста → `com.golosai.app`).
- `golos/e2e/**` (см. К3), `bench/run.py`, `bench/suites/v2.json`, новый `golos/PODPIS.md`, этот отчёт.

## 3. Решения, принятые самостоятельно

1. **«Свой пакет» в коде.** В шести файлах `"com.phoneuse"` был зашит как имя пакета собственного приложения (свои окна для службы спец. возможностей, «не оценивать риск своего UI», «свой экран можно отдавать облачной модели», игнор событий своего оверлея, рутины по уведомлениям не от себя, подсказки по приложениям). После смены applicationId окна приложения приходят с пакетом `com.golosai.app`, и всё это молча сломалось бы (а оригинал OpenPhoneUse, стоящий рядом, считался бы «своим»). Заменил на `BuildConfig.APPLICATION_ID` (одна точка правды). Тест проверяет, что в `src/main/java` не осталось литерала `"com.phoneuse"`.
2. **Тесты, где пакет — данные.** В 5 тестах «свой пакет» был `"com.phoneuse"`; заменил на `com.golosai.app`, смысл тестов не менял. Имена классов (`com.phoneuse.assist.StubRecognitionService`) оставил — они реальные.
3. **Шаг в golos-build.yml** — добавлен, т.к. иначе applicationId собранного APK не виден ни в одном журнале.
4. **Maestro appId** — литералом, а не через `${APP_ID}`: проверить интерполяцию Maestro без эмулятора нельзя; в Python/sh-скриптах appId уже был одной константой `PKG` в каждом файле, на неё же теперь опираются `SERVICE`, `HOOK`, белый список `safe_adb`.
5. **Склонение.** «уведомления ГОЛОС» — название не склоняю (как имя продукта).

## 4. Риски и что не проверено

- **Только на телефоне:** вид иконки на лаунчере (форма маски, themed icon Android 13+), значок в строке уведомлений, название «ГОЛОС» под иконкой и в списке спец. возможностей. Рисунок проверен рендером SVG-копии, не на устройстве.
- **Установка рядом с оригиналом:** новый applicationId = новое приложение. Старый ГОЛОС (`com.phoneuse`) не обновится — его данные (разговоры, модели) не переедут; нужно поставить новый и, при желании, удалить старый. Разрешение спец. возможностей и уведомлений надо выдать заново.
- **Остались видимые «OpenPhoneUse» вне ресурсов** (в Kotlin, вне списка карточки): заголовок уведомлений `Notifier.kt:138` (`NotifyText.title(title, "OpenPhoneUse")`) — виден на всех языках; `WidgetUi.kt:220` `appName`; английские/корейские тексты `tr(...)` (видны в en/ko; в ru — уже ГОЛОС) в `RoutinePermissions`, `PermissionCardView`, `ResultCard`, `DigestScreen`, `Permissions`, `SettingsScreen`, `LicensesScreen`; системный промпт `AgentPrompt.kt:49,100` и `ReplyModule.kt:97` («You are OpenPhoneUse…» — модель представляется старым именем); `LoopbackServer` `<title>`, `ChatExport` `"app"`, `McpOAuth` `client_name`, `PlanAuth.AGENT_NAME`, метка буфера `MessageList`. Тесты `AgentPromptTest`, `PlanAuthTest`, `NotifyTextTest` на это завязаны.
- e2e Maestro и агентные сценарии на эмуляторе в этой ветке не запускались (их workflow на ней не стартуют); проверено только grep, `test_checks.py` и синтаксис.
- `lintRelease` не запускался (в GOLOS build его нет); снятие `translatable="false"` у `app_name` с переводами во всех трёх локалях lint не должно задеть.

## 5. Что нужно изменить в чужих файлах

1. **Следующая карточка «имя в коде»:** заменить перечисленные в п. 4 Kotlin-строки на ГОЛОС/GOLOS (лучше `context.getString(R.string.app_name)` для Notifier/WidgetUi), обновить ключи ru.json и тесты `AgentPromptTest`, `PlanAuthTest`, `NotifyTextTest`, `DrawerTitleTest`. `PlanAuth.AGENT_NAME`/`McpOAuth client_name` — согласовать отдельно (уходят внешним сервисам).
2. **Release-сборка (`.github/workflows/release.yml`)** — шаг уже есть, но для ГОЛОС не годится; сам не менял:
   - `if: github.ref == 'refs/heads/main'` — запуск только с main; для ГОЛОС разрешить ветку релиза (например `golos-*`) или сливать в main.
   - `EXPECTED_CERT` — отпечаток сертификата **автора оригинала**; заменить на SHA-256 ключа владельца (строчными, без двоеточий; как получить — PODPIS.md, шаг 4). То же в `release-check.yml`.
   - Имя файла `OpenPhoneUse.apk` и заголовок `OpenPhoneUse $TAG` → `GOLOS.apk` / `ГОЛОС $TAG`; проверка CHANGELOG требует раздел `## [0.4.0]`.
   - Секреты называются так же, как в PODPIS.md (`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) — после их добавления владельцем можно запустить `release.yml` с `check_only: true`.
3. README/CONTRIBUTING и сайт `docs/` по-прежнему описывают OpenPhoneUse и ссылаются на `docs/media/brand/icon*.png` — оставлены (авторство оригинала, MIT).
