package com.phoneuse.digest

import com.phoneuse.digest.DigestTestData.SMS
import com.phoneuse.digest.DigestTestData.TG
import com.phoneuse.digest.DigestTestData.WA
import com.phoneuse.digest.DigestTestData.at
import com.phoneuse.digest.DigestTestData.chat
import com.phoneuse.digest.DigestTestData.nowMs
import com.phoneuse.digest.DigestTestData.zone
import com.phoneuse.understand.JdbcSqlPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager

/** GOLOS K57: the journal on real SQLite: no duplicates on a repost, the day's counts, 30 days, the wipe, the v1 → v2 upgrade. */
class K57JournalDbTest {
    private val day = DigestJournal.DAY_MS

    private fun journal(db: JdbcSqlPort = DigestTestData.freshDb(), clock: () -> Long = { nowMs }) = DigestJournal(db, FakeBox(), clock, { zone })

    @Test fun aRepostAddsNothingAndIsCountedAsRepeats() {
        val db = DigestTestData.freshDb()
        val j = journal(db)
        val m1 = Triple<String?, String, Long>("Олег", "Машина вышла", at(16))
        val m2 = Triple<String?, String, Long>("Мария", "Кто встретит?", at(16, 30))
        assertEquals(2, j.record(chat(WA, "WhatsApp", "k", "Склад", m1, m2, group = true, conversation = "Склад")))
        assertEquals(0, j.record(chat(WA, "WhatsApp", "k", "Склад", m1, m2, group = true, conversation = "Склад")))
        assertEquals(2L, db.query("SELECT COUNT(*) FROM digest_messages") { it.long(0) }.single())
        val s = j.stats(nowMs - day).single()
        assertEquals(WA, s.packageName)
        assertEquals(2, s.seen)
        assertEquals(2, s.kept)
        assertEquals(2, s.dup)
    }

    @Test fun codesAndBankNoticesAreNotStoredButCounted() {
        val db = DigestTestData.freshDb()
        val j = journal(db)
        j.record(
            chat(
                SMS, "Messages", "s", "Belarusbank",
                Triple("Belarusbank", "Ваш код подтверждения: 482913", at(18)),
                Triple("Belarusbank", "Списание 25,40 BYN, карта *4821. Баланс 310,00 BYN", at(18, 1)),
            ),
        )
        assertEquals(0L, db.query("SELECT COUNT(*) FROM digest_messages") { it.long(0) }.single())
        val s = j.stats(nowMs - day).single()
        assertEquals(1, s.otp)
        assertEquals(1, s.bank)
        val raw = db.query("SELECT day, package, app_label FROM digest_stats") { "${it.string(0)} ${it.string(1)} ${it.string(2)}" }.joinToString()
        assertFalse(raw.contains("482913"))
        assertFalse(raw.contains("Belarusbank"))
    }

    @Test fun keeps30DaysByDefaultAndFollowsTheSetting() {
        var clock = nowMs
        val db = DigestTestData.freshDb()
        val j = journal(db) { clock }
        assertEquals(30, j.retentionDays)
        j.record(chat(WA, "WhatsApp", "a", "A", Triple("A", "двадцать дней", nowMs - 20 * day)))
        j.record(chat(WA, "WhatsApp", "b", "B", Triple("B", "сегодня", nowMs - 60_000)))
        assertEquals(0, j.record(chat(WA, "WhatsApp", "c", "C", Triple("C", "давно", nowMs - 31 * day))))
        assertEquals(listOf("двадцать дней", "сегодня"), j.between(0, Long.MAX_VALUE).map { it.text })
        j.retentionDays = 7
        j.prune()
        assertEquals(listOf("сегодня"), j.between(0, Long.MAX_VALUE).map { it.text })
        clock += 8 * day
        j.prune()
        assertEquals(0L, db.query("SELECT COUNT(*) FROM digest_messages") { it.long(0) }.single())
        assertEquals(0L, db.query("SELECT COUNT(*) FROM digest_stats") { it.long(0) }.single())
    }

    @Test fun headsCountWithoutTheTextAndOpenGivesIt() {
        val j = journal()
        j.record(chat(TG, "Telegram", "ch", "Новости", Triple("Новости", "Пост", at(11)), group = true, conversation = "Новости"))
        j.record(chat(WA, "WhatsApp", "i", "Иван", Triple("Иван", "Привет", at(12))))
        val heads = j.heads(0, Long.MAX_VALUE)
        assertEquals(listOf(WA, TG), heads.map { it.packageName })
        assertTrue(heads.last().channel)
        val opened = j.open(heads.map { it.id })
        assertEquals(setOf("Пост", "Привет"), opened.map { it.text }.toSet())
        assertTrue(opened.first { it.text == "Пост" }.channel)
    }

    @Test fun theWipeClearsMessagesAndCounts() {
        val db = DigestTestData.freshDb()
        val j = journal(db)
        j.record(chat(WA, "WhatsApp", "i", "Иван", Triple("Иван", "Привет", at(12))))
        j.clear()
        assertEquals(0L, db.query("SELECT COUNT(*) FROM digest_messages") { it.long(0) }.single())
        assertEquals(0L, db.query("SELECT COUNT(*) FROM digest_stats") { it.long(0) }.single())
    }

    @Test fun upgradeFromVersion1KeepsTheRows() {
        val db = JdbcSqlPort(DriverManager.getConnection("jdbc:sqlite::memory:"))
        // digest.db as K05 created it (version 1).
        db.exec(
            "CREATE TABLE digest_messages (id TEXT PRIMARY KEY, chat TEXT NOT NULL, package TEXT NOT NULL, app_label TEXT NOT NULL, " +
                "at INTEGER NOT NULL, is_group INTEGER NOT NULL, from_owner INTEGER NOT NULL, body TEXT NOT NULL)",
        )
        db.exec("CREATE INDEX digest_messages_at ON digest_messages(at)")
        val box = FakeBox()
        db.exec(
            "INSERT INTO digest_messages (id, chat, package, app_label, at, is_group, from_owner, body) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            listOf("old", "c1", WA, "WhatsApp", at(9), 0, 0, box.seal("""{"c":"Иван","f":"Иван","t":"Старое"}""")),
        )
        DigestSql.upgrade(1).forEach { db.exec(it) }
        val j = journal(db)
        val old = j.between(0, Long.MAX_VALUE).single()
        assertEquals("Старое", old.text)
        assertFalse(old.channel)
        assertEquals(1, j.record(chat(WA, "WhatsApp", "n", "Анна", Triple("Анна", "Новое", at(10)))))
        assertEquals(1, j.stats(nowMs - day).single().kept)
        // Running the upgrade steps of the current version again changes nothing.
        DigestSql.upgrade(DigestSql.VERSION).forEach { db.exec(it) }
        assertEquals(2, j.between(0, Long.MAX_VALUE).size)
    }
}
