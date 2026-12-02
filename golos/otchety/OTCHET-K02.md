# Отчёт K02 — Страж

Ветка `golos/k02-strazh`. Код проверен прогоном GOLOS build #9 (run 46850568090, коммит d8c3317) — **success**: модульные тесты и debug APK. Прогон #4 (be2f976) упал на одном старом тесте `MessagingToolsTest.sendSmsTheUserDictatedToANameNeedsNoCard`: он проверял пропуск подтверждения, который карточка убирает. Тест переписан (см. п. 3).

## 1. Критерии

| Критерий | Что сделано | Доказательство |
|---|---|---|
| K02-1 | В `RiskGuard` добавлены слова для MONEY, DELETE, SEND, SECURITY на русском, украинском, болгарском и испанском. Кириллица ищется подстрокой без учёта регистра. Испанский ищется по границам слов (`\p{L}`), ударения не учитываются. Добавлен шумовой фильтр `orderNoiseOther`: «История заказов», «Мои заказы», «Мої замовлення», «Моите поръчки», «Mis pedidos», «Historial de pedidos», «Métodos de pago», «Перевести страницу». Суммы в ₽, ₴, руб, грн, лв; слова-подтверждения «ОК / Да / Подтвердить / Confirmar» рядом с суммой. | `RiskGuardMultilingualTest`: на каждом из 4 языков по 5–7 подписей для MONEY, DELETE и SEND и по 7–10 безопасных фраз; проверены сильные слова и границы испанских слов. Прогон #9 зелёный. |
| K02-2 | `RiskGuard.messengerSend` / `matchControl`: в WhatsApp, WhatsApp Business, Telegram (+web, beta, Telegram X), Viber, Signal, Google Messages, Samsung Messages, Gmail и Outlook элемент даёт **сильное** SEND, если в его resource-id есть часть `send` (`send`, `send_button`, `fab_send`, `btn_send`, `sendButton`) или если content-description / текст — короткая подпись отправки на любом языке. Подключено в `ToolExecutor.classify` (тап по номеру элемента) и в `messengerSendAt` (тап по координатам). | `RiskGuardMultilingualTest.unlabeledSendIconInMessengersIsStrongSend` и `sendIconRuleStaysInMessengersAndOnSendControls`. `SendAlwaysConfirmsTest.unlabeledSendIconInWhatsAppTelegramGmailAsksAsSend`: включена ИИ-проверка, модель риск не заявила, карточка всё равно показана. Плюс `aCoordinateTapOnTheSendIconAsksAsSend`. |
| K02-3 | SEND подтверждается всегда. `ConfirmPolicy.SWITCHABLE = {CHANGE}`. `ConfirmPolicyGate` всегда спрашивает для SEND, как бы ни был заявлен `claimed`. В `ToolExecutor` убраны пропуски через `userAuthorized` (тап и `type_text` с submit) и через `FixedSend`. `userFixedSend` теперь всегда возвращает false, поэтому `send_sms` всегда спрашивает. | `SendAlwaysConfirmsTest`: `sendAsksWithTheSwitchOffAndUserAuthorized`, `aRoutinesSavedMessageStillAsks` (экран точно совпадает с FixedSend, карточка всё равно есть), `theGateAsksForSendWhateverTheSwitchOrClaim`. MONEY, SECURITY и DELETE по-прежнему спрашивают. |
| K02-4 | Старые тесты, которые по смыслу проверяли пропуск SEND, переписаны (п. 3). | Прогон #9: success. |

## 2. Изменённые файлы
- `app/src/main/java/com/phoneuse/risk/RiskGuard.kt` — слова на 4 языках, шумовые фразы, суммы, правило «кнопка отправки в мессенджере».
- `app/src/main/java/com/phoneuse/agent/ConfirmPolicyGate.kt` — переключатель влияет только на CHANGE, SEND спрашивается всегда.
- `app/src/main/java/com/phoneuse/agent/ToolExecutor.kt` — только код подтверждения SEND: удалены `userAuthorized` и `composerText`, `userFixedSend` возвращает `false`, SEND всегда требует подтверждения, подключено правило мессенджеров (`classify`, `messengerSendAt`).
- `app/src/main/java/com/phoneuse/app/SettingsStore.kt` — только описание ключа.
- `app/src/main/java/com/phoneuse/ui/settings/SettingsScreen.kt` — только блок переключателя.
- Тесты: новые `risk/RiskGuardMultilingualTest.kt` и `agent/SendAlwaysConfirmsTest.kt`. Изменены `agent/ToolExecutorTest.kt`, `MessagingToolsTest.kt`, `RoutineSendTest.kt`, `RiskJudgeTest.kt`, `ConnectorDispatchTest.kt`.

## 3. Решения, принятые самостоятельно
- **Переключатель:** оставлен, но теперь он касается только CHANGE (будильники и обои). Рядом добавлена строка-замок «Подтверждать перед отправкой сообщений и почты», такая же, как для оплаты и удаления. Почему не убрал совсем: значение `confirm_send` у части пользователей уже сохранено как false. Если убрать переключатель, это значение продолжало бы молча отключать подтверждение CHANGE, и вернуть его из интерфейса было бы нельзя. Ключ хранения не переименован, чтобы не сбросить уже сделанный выбор.
- **SMS, продиктованное дословно** (`userFixedSend`), тоже теперь подтверждается. Это тот же пропуск «пользователь сам разрешил», только без участия модели. Переписаны тесты: `sendSmsTheUserFullyDictatedStillAsks`, `sendSmsTheUserDictatedToANameStillAsks`, `sendWithUserAuthorizedStillConfirms`, `submitWithAuthorizationStillConfirms`, `afterThirdPartyTextUserAuthorizedNeverSkipsTheCard`, `theHelpersUserAuthorizedIsIgnored`, `aDeclarationCannotAuthorizeASend`, `withTheSwitchOffAConnectorSendAlwaysAsks`, а также в `RoutineSendTest` три теста «skipped» заменены на «confirmed». Метод `FixedSend.matches` по-прежнему проверяется напрямую.
- **Звонки не тронуты.** Звонок относится к категории SEND, но пропуск `userAskedCall` («позвони маме», сказанное самим пользователем) оставлен: в карточке перечислены только confirmSend, user_authorized и FixedSend. Если Архитектор хочет подтверждать и звонки, это одна строка в `ToolExecutor.userAskedCall`.
- **«Перевести»** (это и «перевод денег», и «перевод текста») — слабое MONEY, то есть ИИ-проверка может его снять. Фразы «Перевести страницу», «Показать перевод», «Преведи страницата» убираются как шум. Сильные — «Оплатить», «Купить», «Перевод денег», «Переказати», «Pagar», «Comprar» и подобные.
- **Сознательно не добавлены** из-за ложных срабатываний: голое «вход» и «вхід» (совпадают с «Входящие» и «Вхідні»), «в корзину» (совпадает с «Добавить в корзину»), «абонирай», «suscribirse» (подписка на канал), «зареди» (по-болгарски также «загрузить ещё»), испанское «pin» (совпадает с английским «Pin chat»).
- **Правило мессенджеров** ограничено: подпись не длиннее 30 символов, чтобы пузырь сообщения со словом «send» не считался кнопкой; часть resource-id должна быть ровно `send` (`sender_name` и `status_sent` не подходят). Если элемент оказывается MONEY (отправка суммы), категория MONEY сохраняется и становится сильной.

## 4. Риски и что не проверено
- **На телефоне не проверено:** реальные resource-id и content-description кнопок отправки в текущих версиях WhatsApp, Telegram, Gmail, Outlook, Viber, Signal, Google Messages и Samsung Messages. В тестах использованы ожидаемые формы (`com.whatsapp:id/send`, `com.google.android.gm:id/send`, описание «Send» / «Отправить» в Telegram). Нужен прогон на устройстве с русским интерфейсом.
- **Сценарии с «отправить без подтверждения»** (`Routine.sendWithoutConfirm` → `FixedSend`) теперь всегда показывают карточку. Если сценарий запущен, когда пользователь не у телефона, он будет ждать подтверждения. Переключатель в редакторе сценариев остался и теперь вводит в заблуждение (см. п. 5).
- **Ложные срабатывания подстрокой** (кириллица): «плати» совпадёт с «платина», «заказ» — с «заказчик». Это слабое MONEY, ИИ-проверка может его снять.
- **Испанские слова проверяются на любом тексте**, не только на испанском интерфейсе. Слова, совпадающие с английскими («pin», «todo»), из списков категорий исключены.
- **Подсказка модели (`AgentPrompt`)** всё ещё описывает `user_authorized` как способ пропустить подтверждение. Безопасности это не вредит, но модель зря тратит на это шаг.

## 5. Что нужно изменить в чужих файлах
- `agent/ToolExecutor.kt`, `GENERIC_AFFIRMATIVES` (вне кода SEND): добавить «ОК», «Да», «Подтвердить», «Продолжить», «Так», «Підтвердити», «Потвърди», «Aceptar», «Confirmar», «Sí». Сейчас тап по «ОК» в русском диалоге «Удалить фото?» не оценивается по тексту диалога. Независимый слой его пропускает, решает только ИИ-проверка.
- `routine/*` и UI редактора сценариев: убрать или переименовать переключатель «отправить без подтверждения». `RoutineRun.trustSend` в `AgentRunner` больше не даёт отправить без участия пользователя.
- `agent/AgentPrompt.kt`: уточнить, что `user_authorized` не отменяет подтверждения SEND.
- `agent/PointRisk.kt`: при желании перенести туда правило `messengerSendAt` из ToolExecutor, где оно сейчас стоит, потому что файл PointRisk не входит в карточку.
