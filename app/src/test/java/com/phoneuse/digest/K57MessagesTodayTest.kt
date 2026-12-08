package com.phoneuse.digest

import com.phoneuse.digest.DigestTestData.TG
import com.phoneuse.digest.DigestTestData.WA
import com.phoneuse.digest.DigestTestData.at
import com.phoneuse.digest.DigestTestData.chat
import com.phoneuse.digest.DigestTestData.now
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A journal in memory: the day's notices through [DigestCapture], each message once (as the journal keeps them). */
class MemoryJournal(notices: List<IncomingNotice>, var access: Boolean = true) : JournalSource {
    val rows: List<JournalMessage> = notices.flatMap { DigestCapture.capture(it).messages }.distinctBy { it.id }
    var opened = 0

    override fun accessEnabled() = access

    override suspend fun heads(from: Long, to: Long) = rows.filter { it.at in from until to }.sortedByDescending { it.at }.map {
        MessageHead(it.id, it.chatId, it.packageName, it.appLabel, it.at, it.group, it.fromOwner, it.channel)
    }

    override suspend fun open(ids: Collection<String>): List<JournalMessage> {
        opened += ids.size
        val set = ids.toSet()
        return rows.filter { it.id in set }
    }

    override suspend fun stats(since: Long) = listOf(AppDayStats("2026-12-02", "com.google.android.apps.messaging", "Messages", 3, 0, 3, 1, 9))
}

/** GOLOS K57-4: the summary groups app → chat → sender; the quick phrases answer from the journal without the model. */
class K57MessagesTodayTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    private fun journal() = MemoryJournal(DigestTestData.day())

    private suspend fun summary(j: MemoryJournal, app: String? = null, from: String? = null): JournalSummary {
        val w = DailyDigest.window("today", now)
        val heads = j.heads(w.from, w.to).filter { JournalApps.matches(app, it.packageName) }
        return MessagesToday.build(heads, j.open(MessagesToday.toOpen(heads, 12, 300, from)), from)
    }

    @Test fun groupsByAppThenChatThenSender() = runBlocking {
        val s = summary(journal())
        // Today's incoming messages: codes, the store and yesterday's message are not there.
        assertEquals(13, s.total)
        val apps = s.apps.associate { it.app to it.count }
        assertEquals(mapOf("WhatsApp" to 5, "Telegram" to 5, "Gmail" to 2, "Viber" to 1), apps)
        val wa = s.apps.first { it.app == "WhatsApp" }
        assertEquals(setOf("Иван Петров", "Carlos", "Белалко логистика"), wa.chats.map { it.name }.toSet())
        // Personal chats before groups.
        assertEquals("Белалко логистика", wa.chats.last().name)
        val group = wa.chats.last()
        assertTrue(group.group)
        assertEquals(listOf("Олег" to 1, "Мария" to 1), group.senders.sortedBy { it.first }.reversed())
        assertEquals("Мария", group.lastFrom)
        val camp = s.apps.first { it.app == "Telegram" }.chats.first { it.name == "CAMP родители" }
        assertEquals(3, camp.count)
        assertEquals(3, camp.senders.size)
    }

    @Test fun filtersByAppAndSender() = runBlocking {
        val j = journal()
        val tg = summary(j, app = "telegram")
        assertEquals(listOf("Telegram"), tg.apps.map { it.app })
        val ivan = summary(j, from = "иван")
        assertEquals(2, ivan.total)
        assertEquals(listOf("Иван Петров"), ivan.apps.single().chats.map { it.name })
    }

    @Test fun reportIsOnePacketWithinTheLimit() = runBlocking {
        val j = journal()
        val w = DailyDigest.window("today", now)
        val out = MessagesToday.report(w, summary(j), MessagesToday.dropped(j.stats(w.from)), null, now)
        assertTrue(out.length <= MessagesToday.MAX_CHARS)
        val o = Json.parseToJsonElement(out) as JsonObject
        assertEquals(13, (o["messages"] as JsonPrimitive).int)
        assertEquals(3, (o["codes_not_kept"] as JsonPrimitive).int)
        assertEquals(1, (o["bank_not_kept"] as JsonPrimitive).int)
        assertTrue((o["limits"] as JsonPrimitive).content.contains("WhatsApp"))
        val first = ((o["apps"] as JsonArray)[0] as JsonObject)
        assertTrue(first.containsKey("chats"))
        // A tight limit cuts fragments and chats, never the totals.
        val small = MessagesToday.report(w, summary(j), MessagesToday.Dropped(0, 0), null, now, maxChars = 1_500)
        assertTrue(small, small.length <= 1_500)
        val cut = Json.parseToJsonElement(small) as JsonObject
        assertEquals(13, (cut["messages"] as JsonPrimitive).int)
        assertTrue(small, cut.containsKey("more_chats"))
    }

    @Test fun cloudGetsCountsOnly() = runBlocking {
        val w = DailyDigest.window("today", now)
        val out = MessagesToday.cloudReport(w, summary(journal()), null)
        listOf("Иван", "Анна", "контейнер", "Белалко").forEach { assertFalse(it, out.contains(it)) }
        assertTrue(out.contains("\"messages\":13"))
    }

    @Test fun quickPhrasesAreRecognised() {
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.WHO), JournalQuick.parse("Кто мне написал сегодня?"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.WHO), JournalQuick.parse("кто мне сегодня писал"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.APP, "whatsapp"), JournalQuick.parse("что в вотсапе"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.APP, "whatsapp"), JournalQuick.parse("Что в ватсапе?"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.APP, "telegram"), JournalQuick.parse("что в телеграме"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.APP, "telegram"), JournalQuick.parse("что нового в телеге"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.COUNT), JournalQuick.parse("сколько сообщений сегодня"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.COUNT, "whatsapp"), JournalQuick.parse("сколько сообщений в вотсапе"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.WHO, "telegram"), JournalQuick.parse("кто мне написал в телеграме"))
        assertEquals(JournalQuick.Ask(JournalQuick.Kind.WHO), JournalQuick.parse("who texted me today"))
        // Anything longer or different goes to the model.
        assertNull(JournalQuick.parse("кто мне написал сегодня и ответь Ивану"))
        assertNull(JournalQuick.parse("сделай выжимку сообщений"))
        assertNull(JournalQuick.parse("открой вотсап"))
        assertNull(JournalQuick.parse("прочитай сообщения"))
    }

    @Test fun quickAnswerListsAppWhoHowManyAndWhen() = runBlocking {
        val j = journal()
        val who = JournalQuick.answer(JournalQuick.Ask(JournalQuick.Kind.WHO), j, now)
        assertTrue(who, who.startsWith("Сегодня сообщений: 13, чатов: 8."))
        assertTrue(who, who.contains("WhatsApp — 5:"))
        assertTrue(who, who.contains("• Иван Петров — 2, последнее в 09:05"))
        assertTrue(who, who.contains("• Белалко логистика (группа) — 2, последнее в 16:30, Мария"))
        assertTrue(who, who.contains("WhatsApp: сообщения из чатов без звука и прочитанные на компьютере могут не попасть."))
        // About one message per chat is opened: the answer stays fast.
        assertTrue(j.opened <= 8)

        val tg = JournalQuick.answer(JournalQuick.Ask(JournalQuick.Kind.APP, "telegram"), j, now)
        assertTrue(tg, tg.startsWith("Telegram сегодня: сообщений 5, чатов 2."))
        assertFalse(tg, tg.contains("WhatsApp"))

        val count = JournalQuick.answer(JournalQuick.Ask(JournalQuick.Kind.COUNT), j, now)
        assertTrue(count, count.startsWith("Сообщений сегодня: 13 ("))
        assertTrue(count, count.contains("Telegram 5"))
    }

    @Test fun emptyJournalSaysSoAndNamesMissingAccess() = runBlocking {
        val j = MemoryJournal(emptyList(), access = false)
        val r = JournalQuick.answer(JournalQuick.Ask(JournalQuick.Kind.APP, "whatsapp"), j, now)
        assertTrue(r, r.startsWith("Сегодня сообщений из WhatsApp нет."))
        assertTrue(r, r.contains(MessagesToday.NO_ACCESS))
        assertTrue(r, r.contains(MessagesToday.WHATSAPP_NOTE))
    }

    @Test fun healthCountsTheLastDayByApp() = runBlocking {
        val j = MemoryJournal(
            listOf(
                chat(WA, "WhatsApp", "a", "A", Triple("A", "1", now.toInstant().toEpochMilli() - 60_000)),
                chat(TG, "Telegram", "b", "B", Triple("B", "2", now.toInstant().toEpochMilli() - 120_000), Triple("B", "3", now.toInstant().toEpochMilli() - 90_000)),
            ),
        )
        val h = JournalHealth.read(j, now.toInstant().toEpochMilli())
        assertEquals(listOf("Telegram" to 2, "WhatsApp" to 1), h.perApp)
        assertEquals(3, h.otp)
        assertEquals(1, h.bank)
        assertEquals(9, h.dup)
    }
}
