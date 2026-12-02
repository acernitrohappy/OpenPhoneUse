package com.phoneuse.digest

import com.phoneuse.digest.DigestTestData.GM
import com.phoneuse.digest.DigestTestData.SMS
import com.phoneuse.digest.DigestTestData.TG
import com.phoneuse.digest.DigestTestData.WA
import com.phoneuse.digest.DigestTestData.at
import com.phoneuse.digest.DigestTestData.chat
import com.phoneuse.digest.DigestTestData.nowMs
import com.phoneuse.digest.DigestTestData.plain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** K05-1: the digest journal on real SQLite: writing, updates without duplicates, the 7 days, no one-time codes. */
class DigestJournalTest {
    private val day = 24 * 60 * 60 * 1000L

    @Test fun writesOneRowPerMessageWithAppSenderChatTextAndGroupFlag() {
        val j = DigestTestData.journal()
        assertEquals(1, j.record(chat(WA, "WhatsApp", "k1", "Иван", Triple("Иван", "Привет", at(9)))))
        assertEquals(
            1,
            j.record(chat(TG, "Telegram", "k2", "Склад: Олег", Triple("Олег", "Машина вышла", at(10)), group = true, conversation = "Склад")),
        )
        val all = j.between(0, Long.MAX_VALUE)
        assertEquals(listOf("Привет", "Машина вышла"), all.map { it.text })
        val ivan = all[0]
        assertEquals("WhatsApp", ivan.appLabel)
        assertEquals("Иван", ivan.chat)
        assertEquals("Иван", ivan.from)
        assertEquals(at(9), ivan.at)
        assertFalse(ivan.group)
        val group = all[1]
        assertEquals("Склад", group.chat)
        assertEquals("Олег", group.from)
        assertTrue(group.group)
    }

    @Test fun updatesOfTheSameNotificationAddNoDuplicates() {
        val j = DigestTestData.journal()
        val m1 = Triple("Иван", "Привет", at(9))
        val m2 = Triple("Иван", "Сколько стоит?", at(9, 5))
        assertEquals(1, j.record(chat(WA, "WhatsApp", "k", "Иван", m1)))
        // WhatsApp reposts the chat with all its messages: only the new one counts.
        assertEquals(1, j.record(chat(WA, "WhatsApp", "k", "Иван (2 сообщения)", m1, m2)))
        assertEquals(0, j.record(chat(WA, "WhatsApp", "k", "Иван (2 сообщения)", m1, m2)))
        // A plain notification (e-mail) updated with the same content, a new post time.
        assertEquals(1, j.record(plain(GM, "Gmail", "g", "Petr", "Invoice", at(10), "email")))
        assertEquals(0, j.record(plain(GM, "Gmail", "g", "Petr", "Invoice", at(10, 2), "email")))
        val all = j.between(0, Long.MAX_VALUE)
        assertEquals(listOf("Привет", "Сколько стоит?", "Invoice"), all.map { it.text })
        // "(2 сообщения)" is the app's count, not a new chat.
        assertEquals(1, all.filter { it.packageName == WA }.map { it.chatId }.distinct().size)
    }

    @Test fun dropsMessagesOlderThan7Days() {
        var clock = nowMs
        val db = DigestTestData.freshDb()
        val j = DigestTestData.journal(db) { clock }
        j.record(chat(WA, "WhatsApp", "a", "A", Triple("A", "old", nowMs - 6 * day)))
        j.record(chat(WA, "WhatsApp", "b", "B", Triple("B", "fresh", nowMs - 60_000)))
        // Too old already when it arrives.
        assertEquals(0, j.record(chat(WA, "WhatsApp", "c", "C", Triple("C", "ancient", nowMs - 8 * day))))
        assertEquals(listOf("old", "fresh"), j.between(0, Long.MAX_VALUE).map { it.text })
        clock = nowMs + 2 * day
        j.prune()
        assertEquals(listOf("fresh"), j.between(0, Long.MAX_VALUE).map { it.text })
        assertEquals(1L, db.query("SELECT COUNT(*) FROM digest_messages") { it.long(0) }.single())
        // Owner replies follow the same retention.
        j.record(chat(WA, "WhatsApp", "b", "B", Triple(null, "ok", clock - 60_000)))
        assertEquals(1, j.ownerTimes().values.flatten().size)
        clock += 8 * day
        j.prune()
        assertEquals(0L, db.query("SELECT COUNT(*) FROM digest_messages") { it.long(0) }.single())
    }

    @Test fun oneTimeCodesAreNeverStored() {
        val db = DigestTestData.freshDb()
        val j = DigestTestData.journal(db)
        assertEquals(0, j.record(chat(SMS, "Messages", "s1", "Belarusbank", Triple("Belarusbank", "Ваш код подтверждения: 482913", at(18)))))
        assertEquals(0, j.record(plain(SMS, "Messages", "s2", "Google", "G-123456 is your Google verification code", at(18), "msg")))
        assertEquals(0, j.record(chat(TG, "Telegram", "s3", "Telegram", Triple("Telegram", "Код для входа в Telegram: 55821", at(18)))))
        assertEquals(0, j.record(plain(SMS, "Messages", "s4", "Banco", "Tu código de verificación es 7341", at(18), "msg")))
        assertEquals(0, j.record(plain(SMS, "Messages", "s5", "KB국민", "[Web발신] 인증번호 [123456]를 입력해 주세요", at(18), "msg")))
        // A plain question with a number is kept.
        assertEquals(1, j.record(chat(WA, "WhatsApp", "s6", "Иван", Triple("Иван", "Можете отгрузить 2000 мешков?", at(18)))))
        assertEquals(1L, db.query("SELECT COUNT(*) FROM digest_messages") { it.long(0) }.single())
        val raw = db.query("SELECT body FROM digest_messages") { it.string(0).orEmpty() }.joinToString()
        listOf("482913", "123456", "55821", "7341").forEach { assertFalse(raw.contains(it)) }
    }

    @Test fun textIsStoredSealedAndOnlyMessengersAndMailAreKept() {
        val db = DigestTestData.freshDb()
        val j = DigestTestData.journal(db)
        j.record(chat(WA, "WhatsApp", "k", "Иван", Triple("Иван", "Цена на кофе?", at(9))))
        assertEquals(0, j.record(plain("com.android.vending", "Google Play", "p", "Обновлено", "5 приложений", at(9))))
        val row = db.query("SELECT chat, body FROM digest_messages") { it.string(0).orEmpty() to it.string(1).orEmpty() }.single()
        assertFalse(row.second.contains("Цена"))
        assertFalse(row.second.contains("Иван"))
        assertTrue(row.first.matches(Regex("[0-9a-f]{64}")))
        assertEquals("Цена на кофе?", j.between(0, Long.MAX_VALUE).single().text)
    }
}
