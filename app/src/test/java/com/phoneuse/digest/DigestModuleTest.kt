package com.phoneuse.digest

import com.phoneuse.agent.ToolContext
import com.phoneuse.agent.ToolResult
import com.phoneuse.cards.PermissionCard
import com.phoneuse.digest.DigestTestData.now
import com.phoneuse.screen.CompressedScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K05-3: daily_digest refuses a cloud model before reading anything, and works with the local one. */
class DigestModuleTest {
    private class Source(var access: Boolean = true) : DigestSource {
        val journal = DigestTestData.journal().also { j -> DigestTestData.day().forEach { j.record(it) } }
        var reads = 0

        override fun accessEnabled() = access

        override suspend fun messages(from: Long, to: Long): List<JournalMessage> {
            reads++
            return journal.between(from, to)
        }

        override suspend fun ownerTimes(): Map<String, List<Long>> {
            reads++
            return journal.ownerTimes()
        }
    }

    private val ctx = object : ToolContext {
        override val screen: CompressedScreen? = null
        override suspend fun settled(head: String, afterTool: String?, launched: String?): ToolResult = error("no screen here")
    }

    private fun module(source: DigestSource, local: Boolean) = DigestModule(source, { local }, { now })

    @Test fun cloudModelIsRefusedAndNothingIsRead() = runTest {
        val source = Source()
        val r = module(source, local = false).run(DigestModule.NAME, JsonObject(emptyMap()), ctx)
        assertEquals(DigestModule.LOCAL_ONLY, r.output)
        assertTrue(r.output.startsWith("ERROR: "))
        assertEquals(0, source.reads)
        // Even without notification access the answer is the refusal, not a permission card.
        val noAccess = module(Source(access = false), local = false).run(DigestModule.NAME, JsonObject(emptyMap()), ctx)
        assertEquals(DigestModule.LOCAL_ONLY, noAccess.output)
        assertNull(noAccess.card)
    }

    @Test fun localModelGetsTheReport() = runTest {
        val source = Source()
        val r = module(source, local = true).run(DigestModule.NAME, buildJsonObject { put("period", "today") }, ctx)
        val out = Json.parseToJsonElement(r.output) as JsonObject
        assertEquals(8, (out["chats"] as JsonPrimitive).int)
        assertEquals(DailyDigest.basis, (out["basis"] as JsonPrimitive).content)
        assertTrue(source.reads > 0)
    }

    @Test fun localModelWithoutNotificationAccessGetsAPermissionCardOnce() = runTest {
        val m = module(Source(access = false), local = true)
        val first = m.run(DigestModule.NAME, JsonObject(emptyMap()), ctx)
        assertTrue(first.output.contains("permission card"))
        assertEquals(PermissionCard.SETTINGS_NOTIFICATION_LISTENER, (first.card as PermissionCard).settings)
        assertNull(m.run(DigestModule.NAME, JsonObject(emptyMap()), ctx).card)
    }

    @Test fun badPeriodIsAnError() = runTest {
        val r = module(Source(), local = true).run(DigestModule.NAME, buildJsonObject { put("period", "month") }, ctx)
        assertTrue(r.output.startsWith("ERROR: invalid arguments"))
    }

    @Test fun onlyTheLocalProviderCounts() {
        assertTrue(ModelLocality.isLocalMode("LOCAL"))
        listOf("CHATGPT", "API_KEY", "CLAUDE", "GROK", "GEMINI", "COMPATIBLE", null).forEach { assertFalse(ModelLocality.isLocalMode(it)) }
        // Every provider but the local one (card K06 adds AuthMode.LOCAL) is refused.
        com.phoneuse.app.AuthMode.entries.filter { it.name != "LOCAL" }.forEach { assertFalse(it.name, ModelLocality.isLocalMode(it.name)) }
    }

    /** Voice commands reach the tool through its description (no hard-coded phrase matching). */
    @Test fun descriptionNamesTheOwnersPhrasesAndFitsTheLocalModel() {
        val spec = module(Source(), local = true).specs.single()
        assertEquals("daily_digest", spec.name)
        listOf("что сегодня было", "что я пропустил", "доклад за день", "what did I miss").forEach {
            assertTrue(it, spec.description.contains(it))
        }
        // LocalPrompt cuts a tool description at 600 characters.
        assertTrue(spec.description.length <= 600)
        assertNotNull(spec.parameters["properties"])
    }
}
