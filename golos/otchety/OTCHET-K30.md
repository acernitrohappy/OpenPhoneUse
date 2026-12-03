# Отчёт K30 — release-сборка ГОЛОС под ключом владельца

Ветка `golos/k30-reliz` (от `golos-0.4` = 0.4.1, `06b5d47`). Код приложения (`app/src/main/java`), ресурсы и i18n не
менялись; аннотации `@Keep` не понадобились.

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| К1 GOLOS build зелёный, R8-release собирается | Новый job `release-r8` в `golos-build.yml` (параллельно с `build`, ~8 мин): временный ключ раннера (`keytool`, пароль `openssl rand`, маскируется) → `./gradlew assembleRelease`; шаг падает, если в логе нет `> Task :app:minifyReleaseWithR8`. APK не публикуется. | Прогон **#106** (id 47051536403), `37f9070`: оба job — success. Лог: `> Task :app:minifyReleaseWithR8`, `BUILD SUCCESSFUL in 8m 5s`; `build`: `Unit tests: 2010 total, 0 failed, 1 skipped`. |
| К2 release без debuggable и без DEBUG_* | `.github/scripts/golos-release-apk-check.sh`: `aapt2 dump badging` (нет `application-debuggable`), `aapt2 dump xmltree` манифеста (нет `android:debuggable`, нет `DEBUG_*`/`E2eReceiver`), dex (нет `Lcom/phoneuse/e2e/*`). Плюс `BuildConfig.DEBUG` release-варианта (javap) = `false`, а приёмник `DEBUG_*` регистрируется только при `if (BuildConfig.DEBUG)` (`PhoneUseAccessibilityService.kt:66`). Контроль: в job `build` debug-APK обязан иметь `application-debuggable` — иначе проверка ничего не доказывает. | #106, `release-r8`: `debuggable: 0 lines in badging, 0 in the manifest`; `manifest receivers: 21; DEBUG_* / e2e entries: 0`; `dex files: 2; com/phoneuse/e2e classes: 0`; `public static final boolean DEBUG = false;`. |
| К3 verification-metadata, сборка зелёная с ним | `gradle/verification-metadata.xml` (sha256, 484 компонента, 964 хеша) — сгенерирован в CI (`--write-verification-metadata sha256` на `testDebugUnitTest assembleDebug assembleRelease`), затем дополнен прогоном с холодным кэшем и `--refresh-dependencies`. Негативная проверка в `release-r8`: копия с нулевым хешем `activity-1.13.0.aar` → `compileReleaseKotlin` обязан упасть. | #106: `build` и `release-r8` зелёные с проверкой; лог: `Dependency verification failed for configuration ':app:releaseRuntimeClasspath'… activity-1.13.0.aar`, `BUILD FAILED in 2s` (ожидаемо, шаг зелёный). |
| К4 golos-release.yml, без секретов — понятный текст | `.github/workflows/golos-release.yml`: `workflow_dispatch` (`check_only`, по умолчанию `true`), только с веток `golos-*`; секреты → `golos-release-secrets.sh` → декодирование ключа во `$RUNNER_TEMP` (umask 077) → `testDebugUnitTest assembleRelease` → удаление ключа (`if: always()`) → apksigner `--print-certs`, SHA-256 APK и сертификата в summary → артефакт `GOLOS-release-<run_number>` (только при `check_only: false`). Actions закреплены по тем же SHA, что в `golos-build.yml`. | Запуск невозможен: `HTTP 404: workflow golos-release.yml not found on the default branch` — GitHub запускает `workflow_dispatch` только для файлов, которые есть в `main`. Поэтому тот же скрипт проверки секретов прогоняется в `release-r8` без секретов: #106, лог `Нет секретов подписи: RELEASE_KEYSTORE_BASE64 RELEASE_STORE_PASSWORD RELEASE_KEY_ALIAS RELEASE_KEY_PASSWORD. Добавьте секреты по golos/PODPIS.md (шаг 3) и запустите сборку снова.`, exit 1. Подпись и apksigner проверены той же цепочкой на временном ключе (`Verified using v2 scheme: true`). |
| К5 нет секретов в репозитории | Ни ключей, ни паролей, ни `.jks`; временный ключ раннера создаётся и удаляется в job, пароль случайный и маскируется. `.gitignore` уже исключает `*.jks`, `*.keystore`, `keystore.properties`, `.env`. | `git ls-files` — нет `.jks/.keystore/.p12/.pem/keystore.properties/.env`; grep diff на password/secret/token/PRIVATE KEY — только имена секретов и комментарии. |

Прогоны ветки: #94 (3c0aa5a) fail — шаг проверки текста шёл под `bash -e`; #97 (77f9d76), #100 (0425c89) —
success (с временными шагами генерации metadata); #103 (bc1a4a3) fail — metadata с тёплого кэша не содержала
7 BOM/parent-файлов плагинов; #104 (b9a944f) — временный job дополнил metadata с холодного кэша (сам он success,
остальные job ещё со старым файлом); #105 (2cdf31a) fail — негативная проверка через `:app:dependencies` не ловит
подмену (отчёт ленивый); **#106 (37f9070) success**.

## 2. Изменённые файлы

- `.github/workflows/golos-release.yml` — новый.
- `.github/workflows/golos-build.yml` — job `release-r8`; в `APK identity` проверка, что debug-APK debuggable.
- `.github/scripts/golos-release-secrets.sh`, `.github/scripts/golos-release-apk-check.sh` — новые (общие для двух workflow).
- `app/proguard-rules.pro` — правила LiteRT-LM, `kotlin.Metadata`, native-методы, `-dontwarn` для необязательных кодеков commons-compress.
- `gradle/verification-metadata.xml` — новый.
- `.github/workflows/release.yml`, `.github/workflows/release-check.yml` — удалены.

## 3. Решения

- **Release-конфигурация уже была** (`isMinifyEnabled`, `isShrinkResources`, proguard-файлы; `debuggable` у release
  по умолчанию `false`), и R8 уже собирался в K22 (`golos-agent-e2e.yml`). Добавлены только защитные правила:
  LiteRT-LM JNI ищет классы/методы по имени (`InputData$*`, `BenchmarkInfo`, `onMessage`…, см.
  `sources/LiteRT-LM/kotlin/.../jni/litertlm.cc`) и читает `@Tool` через kotlin-reflect → keep пакета и
  `kotlin.Metadata`. Room не используется (SQLite напрямую), kotlinx.serialization, Compose, Glance, WorkManager,
  Gson несут свои consumer-правила; классы приложения и sherpa-onnx уже целиком в keep.
- **DEBUG_* не вынесен в debug source set**: это код в `app/src/main/java` (запрещено трогать); он регистрируется
  динамически только при `BuildConfig.DEBUG`, а в release `DEBUG = false` (доказано). Строки констант `DEBUG_*`
  остаются в dex, т. к. `-keep class com.phoneuse.** { *; }`, но приёмник не создаётся. e2e-приёмник K22 живёт в
  `app/src/debug` и в release отсутствует (манифест и dex проверены).
- **R8 — отдельный job**, а не шаг: параллельно, общее время прогона ~8 мин вместо ~13.
- **check_only по умолчанию `true`**: первый запуск владельца — безопасная проверка секретов. GitHub Release не
  создаётся (в карточке нет); артефакт — при `check_only: false`.
- **Отпечаток сертификата**: необязательная переменная репозитория `GOLOS_RELEASE_CERT_SHA256` (не секрет). Если
  задана — сборка с чужим ключом падает; если нет — предупреждение. Так нет «зашитого» отпечатка автора оригинала.
- **Старые release.yml/release-check.yml удалены** в ветке ГОЛОС: запуск только с `main`, `EXPECTED_CERT` автора
  OpenPhoneUse, файл `OpenPhoneUse.apk`; `release-check.yml` срабатывает на `release: published` и упал бы на любом
  релизе ГОЛОС. В `main` (оригинал) они остаются.

## 4. Риски и непроверенное

- **golos-release.yml целиком не запускался** (нужен файл в `main` для `workflow_dispatch` и секреты владельца).
  Проверены его части: скрипт секретов, R8-сборка с подписью через `RELEASE_*`, apksigner/summary-скрипт. Не
  проверены: декодирование base64 настоящего ключа и шаг с `GOLOS_RELEASE_CERT_SHA256`. Чтобы запустить, файл
  `golos-release.yml` должен попасть в ветку по умолчанию (решение Архитектора/владельца: слить в `main` или
  сделать `golos-0.4` веткой по умолчанию).
- **Только на телефоне**: release-APK после R8 не запускался на устройстве. Сборка зелёная, но ошибки R8 «в рантайме»
  (рефлексия, JNI) видны только при работе: локальная модель LiteRT-LM, голос sherpa-onnx, Claude (Jackson),
  виджеты, MCP. Нужен прогон приёмочного протокола на release-APK.
- **verification-metadata**: файл снят на Linux. При локальной сборке владельца на Windows Gradle запросит
  `aapt2-9.5.1-16666295-windows.jar` (и при обновлении зависимостей — новые артефакты) и упадёт с
  «Dependency verification failed»; лечение — `gradlew --write-verification-metadata sha256 assembleRelease` у себя
  и коммит изменений. `ci.yml` (PR в оригинал, `lintDebug lintRelease`) может потребовать дополнительных lint-артефактов.
  sherpa-onnx AAR — файловая зависимость, проверяется своим SHA-256 в `build.gradle.kts`, не этим файлом.
- Release-APK подписан только схемой v2 (minSdk 30 — достаточно).
- `CONTRIBUTING.md` «Releasing» всё ещё описывает удалённый `release.yml` оригинала.

## 5. Что нужно изменить в чужих файлах

1. `golos/PODPIS.md` (K25): добавить шаг 5 — «Actions → GOLOS release → Run workflow, ветка `golos-…`,
   `check_only: true`; в summary — SHA-256 сертификата; записать его в Settings → Variables → Actions →
   `GOLOS_RELEASE_CERT_SHA256` (строчными, без двоеточий)»; и предупреждение про verification-metadata при локальной сборке на Windows.
2. `CONTRIBUTING.md`: раздел «Releasing» заменить ссылкой на `golos-release.yml` / PODPIS.md.
3. `golos-agent-e2e.yml`: его job `release-check` теперь дублирует `release-r8` (можно убрать при следующей правке).
