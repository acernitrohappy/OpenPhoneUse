package com.phoneuse.digest

import com.phoneuse.digest.DigestTestData.GM
import com.phoneuse.digest.DigestTestData.SMS
import com.phoneuse.digest.DigestTestData.TG
import com.phoneuse.digest.DigestTestData.WA
import com.phoneuse.digest.DigestTestData.at
import com.phoneuse.digest.DigestTestData.chat
import com.phoneuse.digest.DigestTestData.plain
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K57-1/2: one row per message of a notification, the same ids on a repost, codes, passwords and bank notices dropped. */
class K57JournalCaptureTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    @Test fun messagingStyleWithSeveralMessagesGivesOneRowEach() {
        val n = chat(
            WA, "WhatsApp", "wa|belalko", "Белалко логистика: Мария",
            Triple("Олег", "Машина вышла из Бреста", at(16)),
            Triple("Мария", "Кто встретит на таможне?", at(16, 30)),
            Triple(null, "Я встречу", at(16, 40)),
            group = true, conversation = "Белалко логистика",
        )
        val rows = DigestCapture.capture(n).messages
        assertEquals(3, rows.size)
        assertEquals(listOf("Олег", "Мария", ""), rows.map { it.from })
        assertEquals(listOf(false, false, true), rows.map { it.fromOwner })
        assertTrue(rows.all { it.chat == "Белалко логистика" && it.group && !it.channel })
        assertEquals(listOf(at(16), at(16, 30), at(16, 40)), rows.map { it.at })
        assertEquals(3, rows.map { it.id }.distinct().size)
    }

    @Test fun aRepostGivesTheSameIdsSoNothingIsAddedTwice() {
        val m1 = Triple<String?, String, Long>("Иван", "Привет", at(9))
        val m2 = Triple<String?, String, Long>("Иван", "Сколько стоит?", at(9, 5))
        val first = DigestCapture.capture(chat(WA, "WhatsApp", "k", "Иван", m1)).messages.map { it.id }
        val again = DigestCapture.capture(chat(WA, "WhatsApp", "k2", "Иван (2 сообщения)", m1, m2)).messages.map { it.id }
        assertTrue(again.containsAll(first))
        assertEquals(2, again.size)
        // A plain notification posted again (a new post time): the same message.
        val a = DigestCapture.capture(plain(GM, "Gmail", "g", "Petr", "Invoice", at(10), "email")).messages.single().id
        val b = DigestCapture.capture(plain(GM, "Gmail", "g", "Petr", "Invoice", at(10, 2), "email")).messages.single().id
        assertEquals(a, b)
    }

    @Test fun codesPasswordsAndBankNoticesAreDroppedAndCounted() {
        val n = chat(
            SMS, "Messages", "sms|1", "Belarusbank",
            Triple("Belarusbank", "Ваш код подтверждения: 482913", at(18)),
            Triple("Belarusbank", "Списание 25,40 BYN, карта *4821. Баланс 310,00 BYN", at(18, 1)),
            Triple("Belarusbank", "Ваш пароль: Xk7-pq", at(18, 2)),
            Triple("Belarusbank", "Your OTP is 7341", at(18, 3)),
        )
        val c = DigestCapture.capture(n)
        assertTrue(c.messages.isEmpty())
        assertEquals(3, c.otp)
        assertEquals(1, c.bank)
        assertTrue(DigestCapture.isMoneyNotice("Зачисление 1 500,00 ₽ на карту"))
        assertTrue(DigestCapture.isMoneyNotice("Purchase USD 12.50 card *1234"))
        // Business talk about money stays: no bank word, or no amount with a currency.
        assertFalse(DigestCapture.isMoneyNotice("Оплата 5000 USD за контейнер прошла?"))
        assertFalse(DigestCapture.isMoneyNotice("Карта склада обновлена"))
        assertTrue(DigestCapture.isPassword("password: hunter2"))
    }

    @Test fun aBankAppsNotificationIsDroppedWhole() {
        val n = chat("ru.sberbankmobile", "СберБанк", "sb|1", "СберБанк", Triple("СберБанк", "Перевод от Ивана", at(12)))
        val c = DigestCapture.capture(n)
        assertTrue(c.messages.isEmpty())
        assertEquals(1, c.bank)
    }

    @Test fun aTelegramChannelIsMarked() {
        val post = Triple<String?, String, Long>("Новости кофе", "Цены на арабику выросли", at(11))
        val channel = DigestCapture.capture(chat(TG, "Telegram", "tg|ch", "Новости кофе", post, group = true, conversation = "Новости кофе")).messages.single()
        assertTrue(channel.channel)
        val person = DigestCapture.capture(chat(TG, "Telegram", "tg|anna", "Анна", Triple("Анна", "Привет", at(11)))).messages.single()
        assertFalse(person.channel)
        val group = DigestCapture.capture(
            chat(TG, "Telegram", "tg|camp", "CAMP", Triple("Ольга", "Фото", at(11)), group = true, conversation = "CAMP"),
        ).messages.single()
        assertFalse(group.channel)
    }

    @Test fun inboxLinesBecomeMessagesWithTheirSenders() {
        val n = IncomingNotice(
            key = "sms|inbox", packageName = SMS, appLabel = "Messages", category = "msg", title = "2 новых сообщения",
            text = "", postedAt = at(14), lines = listOf("Иван: Буду в 5", "Анна: Ок"),
        )
        val rows = DigestCapture.capture(n).messages
        assertEquals(listOf("Иван" to "Буду в 5", "Анна" to "Ок"), rows.map { it.from to it.text })
    }
}
