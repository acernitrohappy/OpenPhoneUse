# Отчёт K21 — доступность, сценарии под 0.2.1, два набора испытаний

Ветка `golos/k21-dostupnost-testy` (от `golos-0.3-base`, `11f8b76`).
Прогоны на коде приложения и испытаний этой карточки (коммит `e4ea1ae`):
- **GOLOS emulator №6** (run 46935371814) — **success**, все 8 проверок зелёные с первой попытки;
- **GOLOS build №54** (run 46935371824) — failure: 1891 тестов, 1 упал — мой новый `AccessibilityLabelsTest.theSheetHasNoUnnamedDragHandle`
  (тест искал подпись ручки в аргументах `ModalBottomSheet(...)`, а она в замыкающей лямбде). Исправлен только тест
  (коммит `GOLOS K21: the handle test reads the sheet's content lambda`). Итог повторного прогона — в сообщении архитектору.

`python3 tools/check_tr.py` — **0 пропусков** (1352 строки, LangRu.kt перегенерирован).
`python3 -I golos/e2e/test_checks.py` — 21 тест, OK (шаг «Self-test» в прогоне №6 — success).

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| K21-1: доступность на эмуляторе — 0 пропусков | Н1: у `ModelSheet` `dragHandle = null`, ручка нарисована в самом листе как кнопка «Закрыть выбор модели» (закрывает лист через `sheetState.hide()`); Н3: поле «ID модели» — `semantics { contentDescription = MODEL_ID_FIELD_LABEL }`; Н2: поле на экране рутин — «Новая рутина своими словами». Новые экраны в проверке: `voice-notice` (окно первого запуска K20) и `nudges` («Помощь заранее») | №6: «Экранов: 14, нажимаемых элементов: 103, без подписи: **0**» (было 3 в K19 №4); модульный `ui/chat/AccessibilityLabelsTest` (3 теста: русские подписи; каждое `BasicTextField` в ModelSheet.kt и RoutinesScreen.kt с `contentDescription`; у листа нет своей безымянной ручки) |
| K21-1: сценарий 4 без координат | `flows/04-cloud-refusal.yaml`: `tapOn: "ID модели"` вместо `below/leftOf/above` | №6: 04-cloud-refusal pass |
| K21-2: сценарии и проверки под 0.2.1 | `check_switches.DEFAULTS["0.2.1"]` (+ `--defaults 0.2.1`): «Голосовое подтверждение» вкл., **«Только локальный голос» вкл.**, «Разрешить облачную модель» выкл., **«Искать места в интернете» выкл.**; имя переключателя может продолжаться состоянием («… off»). Сценарий 01: окно «Голос остаётся на телефоне» при первом запуске, «Позже», окно не возвращается после перезапуска; заголовок списка «ГОЛОС». Сценарий 02: те же 4 значения (+ экран «Помощь заранее»). Голосовое «да» на заблокированном экране сценарием не проверить (эмулятор не заблокировать и не заговорить) — это `VoiceConfirmLockTest` (K20), записано в сценарии и PHONE-TEST.md | №6: 01–04 pass; switches: 4 × OK (settings-voice.xml, nudges.xml); `test_checks.SwitchDefaultsTest` (4 теста, в т.ч. старый дамп K19 с «выкл.» теперь падает) |
| K21-3: предохранитель `phone/` | `phone/safe_adb.py` — единственный путь к adb: белый список команд целиком (`getprop`, `dumpsys package com.phoneuse`, `uiautomator dump` в `/data/local/tmp`, `screencap`, `input keyevent BACK/WAKEUP`, `input swipe`, `am start` своей активности), чёрный список (`pm clear/uninstall/install/grant…`, `rm`, `input text`, `settings put`, `setprop`, `am force-stop`, цепочки `;&|`), касание — только `tap_label()` по имени из `SAFE_TAPS` (5 экранов + «Модель: …»), никогда по переключателю (`checkable`) и никогда по элементу со словом подтверждения (`CONFIRM`: да, ок, отправить, позвонить, скачать, сохранить, удалить, разрешить, позже, отмена…). Статика в `test_checks.py`: в `phone/` нет `pm clear`, `clearState`, `rm`, `uninstall`, `input text`, `input tap <число>`, `subprocess` вне safe_adb; все `tap(root, …)` — безопасные имена; каждый тест начинается с `plan(...)` (печать «Что сделаю / Чего не сделаю») | `test_checks.PhoneSuiteFuseTest` (5 тестов; проверено, что вставка `pm clear` или `input tap 100 200` в run_phone.py роняет тест); №6 шаги «safe phone suite on the emulator» и «the phone suite changed no app settings» — success: набор прошёл на эмуляторе, md5 обоих файлов DataStore (`settings.preferences_pb`, `GlanceAppWidgetManager…`) до и после совпали |
| K21-3: `emulator/` отказывается на не-эмуляторе | `emulator/require_emulator.sh` — первым делом в `run_emulator.sh`, до локали и установки: ровно одно устройство; `ro.kernel.qemu` = 1 (любое другое значение — отказ; если свойство не задано вовсе — нужен `ro.boot.qemu` = 1); серийный `emulator-*` или железо `ranchu/goldfish`; затем `ANDROID_SERIAL` и `maestro --device`. Код 3 и «REFUSED» | `test_checks.EmulatorGuardTest` (5 тестов, поддельный adb): телефон (`qemu=0`, пусто, «qemu=1 без ranchu») — код 3, до устройства не дошли `install/setprop/root/pm/maestro/uiautomator/logcat`; эмулятор проходит; статика: охрана раньше первой команды к устройству, каждый сценарий с `clearState` помечен EMULATOR ONLY. №6: `device: serial=emulator-5554 ro.kernel.qemu=1 ro.boot.qemu=1 ro.hardware=ranchu` → `emulator confirmed` |
| K21-4: GOLOS emulator и GOLOS build зелёные; check_tr 0 | см. шапку | emulator №6 success; build — повторный прогон (сообщение архитектору); check_tr 0 |
| Мелочи K19: «ГБ/МБ» | `model/manager/ModelSizes.format()` с единицами через перевод («2,59 ГБ», «24 МБ», «2.59 GB» по-английски) | `model/manager/ModelSizesTest` (2 теста). **На экране пока «GB/MB»**: форматирование живёт в `ui/settings/ModelManagerScreen.gb()` — файл K22/K23, не трогал (раздел 5). Сценарий 03 принимает обе записи `(GB\|ГБ)` |
| Мелочи K19: заголовок «ГОЛОС» | `DrawerContent`: `Text(DRAWER_TITLE)`, `tr("GOLOS", "GOLOS")` → «ГОЛОС»; applicationId, пакеты, `PlanAuth.AGENT_NAME`, буфер обмена не трогал | `ui/chat/DrawerTitleTest` (2 теста); №6 сценарий 01: `assertVisible "ГОЛОС"`, `assertNotVisible "OpenPhoneUse"` |
| PHONE-TEST.md | Переписан: только безопасный набор; PowerShell; platform-tools с официальной страницы Google; Python с python.org; раздел «Убедиться, что подключён нужный телефон» (`adb devices -l`, `model:`, серийный номер, `--serial`; тест сам печатает модель/номер и ждёт «да»); что тесты никогда не делают; что в дампах видно личное | файл |

## 2. Изменённые файлы

Приложение (`app/src/main/java/com/phoneuse/`): `ui/chat/ModelSheet.kt`, `ui/routines/RoutinesScreen.kt`, `ui/chat/DrawerContent.kt` (заголовок списка разговоров — найден здесь), новый `model/manager/ModelSizes.kt`, `i18n/LangRu.kt` (генерация); `tools/i18n/ru.json` (+5: «Закрыть выбор модели», «Новая рутина своими словами», «ГОЛОС», «ГБ», «МБ»).
Тесты: новые `ui/chat/AccessibilityLabelsTest.kt`, `ui/chat/DrawerTitleTest.kt`, `model/manager/ModelSizesTest.kt`.
Испытания: `golos/e2e/{common,flows,screens,run_emulator.sh}` → `golos/e2e/emulator/` (git mv); новые `emulator/require_emulator.sh`, `emulator/common/start-clean.yaml`, `emulator/screens/{voice-notice,nudges}.yaml`; изменены `emulator/common/start.yaml`, `emulator/flows/01…04`, `emulator/run_emulator.sh`, `check_switches.py`, `verdict.py`, `test_checks.py`, `PHONE-TEST.md`; новые `golos/e2e/phone/{safe_adb.py,run_phone.py}`. Общие анализаторы (`check_a11y.py`, `check_permissions.py`, `check_switches.py`, `verdict.py`) остались в `golos/e2e/` — их читают оба набора.
`.github/workflows/golos-emulator.yml`: пути `emulator/`, пуш-триггер и на эту ветку, два новых шага-проверки.
`golos/otchety/OTCHET-K21.md`.

## 3. Решения, принятые самостоятельно

1. **Ручка листа — своя, а `dragHandle = null`.** В дампе K19 безымянными были и обёртка Material, и сама ручка; исходников material3 (BOM 2026.09) в среде нет, угадывать, какая обёртка нажимаема, не стал. Своя ручка — подписанная кнопка 48×24 dp, закрывает лист; перетаскивание вниз по-прежнему работает за весь лист. Цена: нет действий TalkBack «развернуть/свернуть» у ручки (лист и так всегда развёрнут, `skipPartiallyExpanded`).
2. **Подпись поля рутин** — новая фраза «Новая рутина своими словами», а не подсказка «например: …» (как в Composer): подсказка звучит как пример, не как имя поля.
3. **Заголовок** через `tr("GOLOS", "GOLOS")`: по-русски «ГОЛОС», по-английски/корейски «GOLOS».
4. **«ГБ/МБ»: форматтер в `model/manager`, экран не тронут** — карточка разрешает `model/manager/*` и запрещает `ui/settings/*`, а `gb()` лежит в `ui/settings/ModelManagerScreen.kt`. Правило «не правь чужой файл» поставил выше. Нужна одна строка (раздел 5).
5. **Телефонный набор — Python + adb, без Maestro**: на телефон ничего не ставится (Maestro ставит два служебных приложения), есть один охранник команд, работает в обычном Windows-Python. Навигация — по дампу: находит элемент по имени и касается его центра.
6. **Вопросы приложения телефонный набор не трогает вовсе**: даже «Позже» в окне первого запуска меняет состояние (окно больше не покажется), а «Назад» в нём = тот же ответ. Набор останавливается (код 2) и просит ответить самому. Так же — экран блокировки и чужое приложение на экране.
7. **Телефонный набор гоняется в CI на эмуляторе** (после разрушительного набора, на приложении в обычном состоянии) с проверкой md5 файлов настроек до и после — доказательство, что он работает и ничего не меняет. Базы данных (`databases/`) не сравниваются: SQLite может переписать файл при открытии без изменения данных — ложные падения.
8. **`ro.kernel.qemu` не задан** (на новых образах его может не быть) — тогда требуется `ro.boot.qemu = 1`; если `ro.kernel.qemu` задан и ≠ 1 — отказ, как в карточке. На API 34 оба равны 1 (№6).
9. **Сценарии получили общий `start-clean.yaml`** (запуск с `clearState` + ожидание окна K20) и `start.yaml` (+ «Позже»): без этого после K20 все сценарии упёрлись бы в окно «Голос остаётся на телефоне».
10. Из PHONE-TEST.md убран раздел про дампы WhatsApp/Telegram/Gmail (K19): он не тест, использует `adb shell rm` и снимает чужую переписку; карточка просит «только безопасный набор». Если он нужен K22 — вернуть отдельным документом.

## 4. Риски и что не проверено (видно только на телефоне)

- Телефонный набор **на настоящем телефоне не запускался** (только эмулятор №6 и имитация adb); PowerShell-команды на Windows не проверены. Возможные трудности: Xiaomi без «Отладка по USB (настройки безопасности)» — касания не пройдут; оболочки Samsung/Xiaomi с другой разметкой — `swipe` в середине экрана, не найденная строка → остановка «не нашёл …, прокручивая экран» (безопасно, но тест не пройдёт).
- На телефоне владельца приложение может быть не на главном экране, идти задача, открыт чат: набор возвращается только кнопкой «Назад» и только если видит «Назад»/список/лист; иначе останавливается. Нажатие «Назад» на карточке подтверждения, если она вдруг откроется, — отказ, не согласие.
- Дампы и картинки телефона содержат названия разговоров и адрес аккаунта — предупреждено в PHONE-TEST.md; файл дампа остаётся на телефоне в `/data/local/tmp` (недоступен приложениям; удалять его набору запрещено).
- TalkBack вживую не слушался: проверено наличие подписей в дереве, не произношение. Ручку листа и поля стоит один раз послушать.
- `CONFIRM` — список слов; кнопка подтверждения с необычным словом прошла бы этот фильтр, но её всё равно нет в `SAFE_TAPS` (касание только по 6 перечисленным именам).
- Повторный прогон GOLOS emulator на коммите с отчётом (меняется только тест Kotlin и отчёт) — итог в сообщении архитектору.

## 5. Что нужно изменить в чужих файлах

- `app/src/main/java/com/phoneuse/ui/settings/ModelManagerScreen.kt` (K22/K23) — чтобы на экране было «ГБ/МБ»:
  ```kotlin
  private fun gb(bytes: Long): String = com.phoneuse.model.manager.ModelSizes.format(bytes)
  ```
  После этого сценарий 03 пройдёт без правки (принимает обе записи); можно сузить его до `ГБ/МБ`. То же для `ui/settings/LocalModelScreen.mb()` (там двоичные ГиБ — отдельное решение).
- `ui/settings/NudgeSettingsScreen.kt` (`KindRow`, `SwitchLine`): подпись переключателя `"$title ${tr("on"…)/tr("off"…)}"` по-русски читается «… off/on» — `tools/check_tr.py` не видит `tr()` внутри строкового шаблона, поэтому перевода нет и пропуск не считается. Лучше `stateDescription` в `PuSwitch` (состояние TalkBack и так говорит сам) или вынести `tr("on")` в переменную. Тогда `check_tr.py` (не мой файл) потребует «вкл.»/«выкл.» в ru.json.
- `golos/RELIZ-0.2.md`: размеры Vosk/T-one/Supertonic в МиБ против десятичных МБ в приложении (находка K19, не трогал).
