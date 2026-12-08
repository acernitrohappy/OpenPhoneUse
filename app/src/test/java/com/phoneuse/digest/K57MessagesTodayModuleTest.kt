package com.phoneuse.digest

import com.phoneuse.agent.ToolContext
import com.phoneuse.agent.ToolResult
import com.phoneuse.cards.PermissionCard
import com.phoneuse.digest.DigestTestData.now
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K57-4: messages_today gives the local model one packet from the journal and a cloud model counts only. */
class K57MessagesTodayModuleTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    private val ctx = object : ToolContext {
        override val screen: CompressedScreen? = null
        override suspend fun settled(head: String, afterTool: String?, launched: String?): ToolResult = error("no screen here")
    }

    private fun module(j: JournalSource, local: Boolean) = MessagesTodayModule(j, { local }, { now })

    @Test fun localModelGetsNamesAndTextsInOneResult() = runTest {
        val j = MemoryJournal(DigestTestData.day())
        val r = module(j, local = true).run(MessagesTodayModule.NAME, JsonObject(emptyMap()), ctx)
        assertTrue(r.output, r.output.contains("Иван Петров"))
        assertTrue(r.output, r.output.contains("\"messages\":13"))
        assertTrue(r.output.length <= MessagesToday.MAX_CHARS)
        val wa = module(j, local = true).run(MessagesTodayModule.NAME, buildJsonObject { put("app", "whatsapp") }, ctx)
        assertFalse(wa.output, wa.output.contains("Анна"))
        val ivan = module(j, local = true).run(MessagesTodayModule.NAME, buildJsonObject { put("from", "Иван") }, ctx)
        assertTrue(ivan.output, ivan.output.contains("\"messages\":2"))
    }

    @Test fun cloudModelGetsCountsOnlyAndNothingIsOpened() = runTest {
        val j = MemoryJournal(DigestTestData.day())
        val r = module(j, local = false).run(MessagesTodayModule.NAME, JsonObject(emptyMap()), ctx)
        listOf("Иван", "Анна", "контейнер").forEach { assertFalse(it, r.output.contains(it)) }
        assertTrue(r.output.contains("\"messages\":13"))
        assertEquals(0, j.opened)
    }

    @Test fun noAccessAsksOnceAndBadArgumentsAreRefused() = runTest {
        val m = module(MemoryJournal(emptyList(), access = false), local = true)
        val first = m.run(MessagesTodayModule.NAME, JsonObject(emptyMap()), ctx)
        assertEquals(PermissionCard.SETTINGS_NOTIFICATION_LISTENER, (first.card as PermissionCard).settings)
        assertEquals(null, m.run(MessagesTodayModule.NAME, JsonObject(emptyMap()), ctx).card)
        val bad = module(MemoryJournal(emptyList()), local = true).run(MessagesTodayModule.NAME, buildJsonObject { put("app", "icq") }, ctx)
        assertTrue(bad.output.startsWith("ERROR: invalid arguments"))
        val badSince = module(MemoryJournal(emptyList()), local = true).run(MessagesTodayModule.NAME, buildJsonObject { put("since", "25:99") }, ctx)
        assertTrue(badSince.output.startsWith("ERROR: invalid arguments"))
    }

    @Test fun sinceTakesATimeOfToday() {
        val w = MessagesTodayModule.window("16:00", now)
        assertNotNull(w)
        assertEquals(now.withHour(16).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli(), w!!.from)
        // A time still ahead is yesterday's.
        val late = MessagesTodayModule.window("23:30", now)!!
        assertEquals(now.minusDays(1).withHour(23).withMinute(30).withSecond(0).withNano(0).toInstant().toEpochMilli(), late.from)
        assertEquals("yesterday", MessagesTodayModule.window("yesterday", now)!!.period)
    }
}
