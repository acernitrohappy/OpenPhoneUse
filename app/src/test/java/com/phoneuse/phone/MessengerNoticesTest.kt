package com.phoneuse.phone

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.risk.RiskCategory
import com.phoneuse.ui.chat.ConfirmSubject
import com.phoneuse.ui.chat.confirmCopy
import com.phoneuse.ui.chat.confirmSubject
import com.phoneuse.voice.ConfirmSpeech
import com.phoneuse.voice.SpeechLang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K38: reading messenger, mail and SMS notifications (fixtures as AndroidMessengerSource reads them). */
class MessengerNoticesTest {
    @After fun language() = Lang.choose(null)

    private fun wa(key: String, who: String, vararg texts: String?, at: Long, canReply: Boolean = true) = MessengerNotice(
        key = key, packageName = "com.whatsapp", title = who, text = texts.lastOrNull().orEmpty(), postedAt = at,
        messages = texts.mapIndexed { i, t -> NoticeMessage(who, t, at - (texts.size - 1 - i) * 1000L) },
        canReply = canReply,
    )

    @Test fun groupsBySenderNewestFirstAcrossNotifications() {
        val chats = MessengerReader.chats(
            listOf(
                wa("k1", "Иван", "Привет", "Ты где?", at = 10_000),
                MessengerNotice("k2", "org.telegram.messenger", "Мария", "Созвонимся?", 20_000,
                    messages = listOf(NoticeMessage("Мария", "Созвонимся?", 20_000)), canReply = true),
                // The same WhatsApp chat posted again (MessagingStyle keeps each message's own time): one chat, the
                // repeated message only once.
                MessengerNotice(
                    "k3", "com.whatsapp", "Иван", "Жду", 30_000, canReply = true,
                    messages = listOf(NoticeMessage("Иван", "Ты где?", 10_000), NoticeMessage("Иван", "Жду", 30_000)),
                ),
            ),
        )
        assertEquals(listOf("Иван", "Мария"), chats.map { it.who })
        val ivan = chats[0]
        assertEquals("WhatsApp", ivan.app)
        assertEquals(listOf("Привет", "Ты где?", "Жду"), ivan.lines.map { it.text })
        assertEquals(listOf("k3", "k1"), ivan.keys)
        assertEquals("k3", ivan.replyKey)
        assertEquals("Telegram", chats[1].app)
    }

    @Test fun groupConversationKeepsEachSender() {
        val n = MessengerNotice(
            "g", "com.whatsapp", "Семья", "", 5_000, conversationTitle = "Семья", group = true,
            messages = listOf(NoticeMessage("Мама", "Обед в 3", 4_000), NoticeMessage(null, "Ок", 4_500), NoticeMessage("Папа", "Хлеб купи", 5_000)),
        )
        val c = MessengerReader.chats(listOf(n)).single()
        assertEquals("Семья", c.who)
        assertTrue(c.group)
        // The owner's own "Ок" is not a new message.
        assertEquals(listOf("Мама" to "Обед в 3", "Папа" to "Хлеб купи"), c.lines.map { it.from to it.text })
    }

    @Test fun plainMailAndSmsNotificationsAreOneMessage() {
        val mail = MessengerNotice("m", "com.google.android.gm", "Ольга Петрова", "Счёт за ноябрь\nДобрый день, прикладываю счёт", 1_000)
        val sms = MessengerNotice("s", "com.google.android.apps.messaging", "+7 900 111-22-33", "Я подъехал", 2_000)
        val chats = MessengerReader.chats(listOf(mail, sms))
        assertEquals(listOf("+7 900 111-22-33", "Ольга Петрова"), chats.map { it.who })
        assertEquals(MessengerApps.Kind.MAIL, chats[1].kind)
        assertEquals("Счёт за ноябрь\nДобрый день, прикладываю счёт", chats[1].lines.single().text)
        assertNull("mail and SMS here have no reply action", chats[1].replyKey)
    }

    @Test fun onlyMessengerMailAndSmsAppsAndNeverSummariesSecretOrOngoing() {
        val chats = MessengerReader.chats(
            listOf(
                MessengerNotice("x1", "com.vkontakte.android", "Пётр", "Привет", 1),
                MessengerNotice("x2", "com.example.shop", "Скидки", "-50%", 2),
                wa("x3", "Иван", "2 новых сообщения", at = 3).copy(summary = true),
                wa("x4", "Иван", "Секрет", at = 4).copy(secret = true),
                wa("x5", "Иван", "Голосовое отправляется", at = 5).copy(ongoing = true),
                // Only the owner's own message: nothing new from anyone.
                MessengerNotice("x6", "com.whatsapp", "Анна", "", 6, messages = listOf(NoticeMessage(null, "Я дома", 6))),
            ),
        )
        assertTrue(chats.toString(), chats.isEmpty())
    }

    @Test fun mediaIsNotOpenedAndCodesAreMasked() {
        val c = MessengerReader.chats(listOf(wa("k", "Иван", null, "Твой код 482913 никому не говори", at = 2_000))).single()
        assertEquals("[첨부]", c.lines[0].text)
        assertFalse(c.lines[1].text, "482913" in c.lines[1].text)
    }

    @Test fun bankSendersAreNeverRead() {
        val chats = MessengerReader.chats(
            listOf(
                MessengerNotice("b1", "com.google.android.apps.messaging", "Сбербанк", "Списание 5000 р. Баланс 12000", 1_000),
                wa("b2", "Tinkoff", "Перевод 300 ₽", at = 2_000),
                wa("ok", "Иван", "Привет", at = 3_000),
            ),
        )
        val bank = chats.filter { it.bank }
        assertEquals(2, bank.size)
        assertTrue(bank.all { it.lines.isEmpty() })
        assertEquals(listOf("Иван"), chats.filter { !it.bank }.map { it.who })
    }

    @Test fun appFilter() {
        val all = listOf(
            wa("w", "Иван", "1", at = 1),
            MessengerNotice("t", "org.telegram.messenger", "Мария", "2", 2),
            MessengerNotice("g", "com.google.android.gm", "Ольга", "3", 3),
            MessengerNotice("s", "com.android.mms", "900", "4", 4),
        )
        assertEquals(listOf("Иван"), MessengerReader.chats(all, "whatsapp").map { it.who })
        assertEquals(listOf("Мария"), MessengerReader.chats(all, "telegram").map { it.who })
        assertEquals(listOf("Ольга"), MessengerReader.chats(all, "mail").map { it.who })
        assertEquals(listOf("900"), MessengerReader.chats(all, "sms").map { it.who })
        assertEquals(4, MessengerReader.chats(all, null).size)
    }

    @Test fun replyGoesOnlyThroughAMutableFreeTextAction() {
        val markRead = ReplyActionInfo(semanticReply = false, freeFormInput = false, mutable = false)
        val reply = ReplyActionInfo(semanticReply = true, freeFormInput = true, mutable = true)
        val other = ReplyActionInfo(semanticReply = false, freeFormInput = true, mutable = true)
        assertEquals(1, ReplyActions.pick(listOf(markRead, reply)))
        assertEquals("the semantic reply first", 2, ReplyActions.pick(listOf(markRead, other, reply)))
        assertEquals(1, ReplyActions.pick(listOf(markRead, other)))
        assertNull("no RemoteInput", ReplyActions.pick(listOf(markRead)))
        assertNull("immutable: the text would be lost", ReplyActions.pick(listOf(reply.copy(mutable = false))))
        assertNull("system smart action", ReplyActions.pick(listOf(reply.copy(contextual = true))))
        assertNull(ReplyActions.pick(emptyList()))
    }

    @Test fun spokenTextInRussian() {
        Lang.choose(AppLanguage.RUSSIAN)
        val c = MessengerReader.chats(listOf(wa("k", "Иван Тестов", "Привет", "Ты где?", at = 2_000))).single()
        assertEquals("WhatsApp: Иван Тестов — 2 сообщения: «Привет»; «Ты где?».", MessengerReader.speak(c, named = true))
        assertEquals("WhatsApp: 2 сообщения.", MessengerReader.speak(c, named = false))
        assertEquals("[вложение]", MessengerReader.attachment())
        assertEquals("1 сообщение", MessengerReader.count(1, MessengerApps.Kind.MESSENGER))
        assertEquals("5 сообщений", MessengerReader.count(5, MessengerApps.Kind.MESSENGER))
        assertEquals("12 сообщений", MessengerReader.count(12, MessengerApps.Kind.MESSENGER))
        assertEquals("22 сообщения", MessengerReader.count(22, MessengerApps.Kind.MESSENGER))
        assertEquals("21 письмо", MessengerReader.count(21, MessengerApps.Kind.MAIL))
    }

    @Test fun confirmationCardNamesSenderAppAndWholeText() {
        val summary = MessengerReply.confirmSummary("Иван Тестов", "WhatsApp", "Буду в семь\nи с тортом")
        assertEquals(Triple("Иван Тестов", "WhatsApp", "Буду в семь\nи с тортом"), MessengerReply.parse(summary))
        assertNull(MessengerReply.parse("Send text → 123\nhi"))
        val copy = confirmCopy(RiskCategory.SEND, summary)
        assertEquals("답장 확인", copy.kicker)
        assertTrue(copy.question, "Иван Тестов" in copy.question && "WhatsApp" in copy.question)
        assertEquals(listOf("Буду в семь\nи с тортом"), copy.details)
        val subject = confirmSubject(RiskCategory.SEND, summary)
        assertEquals(ConfirmSubject.Kind.SMS, subject.kind)
        assertEquals("Иван Тестов, WhatsApp", subject.recipient)
        // Read out: who, the app and the text; a spoken "yes" counts for a short reply (not button-only).
        val spoken = ConfirmSpeech.prompt(RiskCategory.SEND, summary, SpeechLang.RU)
        assertTrue(spoken, "Иван Тестов" in spoken && "WhatsApp" in spoken && "Буду в семь" in spoken)
        assertFalse(ConfirmSpeech.buttonOnly(RiskCategory.SEND, summary))
        Lang.choose(AppLanguage.RUSSIAN)
        val ru = confirmCopy(RiskCategory.SEND, MessengerReply.confirmSummary("Иван Тестов", "WhatsApp", "Буду в семь"))
        assertEquals("Подтвердите ответ", ru.kicker)
        assertEquals("Отправить ответ в WhatsApp? Кому: Иван Тестов", ru.question)
    }
}
