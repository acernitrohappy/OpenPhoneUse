package com.phoneuse.diagnostics

import com.phoneuse.digest.JournalHealth
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** GOLOS K57-5: the self-check's S7 «Журнал сообщений» block, and the runner's one call to the journal before the model. */
class K57MessageJournalCheckTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    @Test fun s7CountsByAppDropsAndRepeats() {
        val (summary, lines) = SelfCheck.messageLines(JournalHealth(listOf("WhatsApp" to 15, "Telegram" to 8), otp = 3, bank = 1, dup = 40, accessOn = true))
        assertEquals("Журнал: записей за сутки — 23", summary)
        assertEquals("Записей за сутки: 23 (WhatsApp 15, Telegram 8)", lines[0].text)
        assertEquals("Отброшено: коды и пароли — 3, банк — 1 · дубликатов отсеяно: 40", lines[1].text)
        assertEquals(CheckMark.OK, CheckMark.worst(lines.mapNotNull { it.mark }))
        assertEquals("S7", Scenario.MESSAGES.code)
        assertEquals("Журнал сообщений", Scenario.MESSAGES.title)
    }

    @Test fun s7WarnsWithoutNotificationAccess() {
        val (_, lines) = SelfCheck.messageLines(JournalHealth(emptyList(), 0, 0, 0, accessOn = false))
        assertEquals(CheckMark.WARN, CheckMark.worst(lines.mapNotNull { it.mark }))
    }

    @Test fun theRunnerAsksTheJournalOnceBeforeAnyModel() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val runner = File(dir, "com/phoneuse/app/AgentRunner.kt").readText()
        val stored = runner.indexOf("val id = storeUserMessage(")
        val journal = runner.indexOf("com.phoneuse.digest.JournalQuickRun.reply(context, text)")
        val firstClient = runner.indexOf("CloudRun.client(backend, options, http")
        assertTrue("stored $stored, journal $journal, client $firstClient", stored in 0 until journal && journal < firstClient)
        assertEquals(1, Regex("JournalQuickRun\\.reply").findAll(runner).count())
        // Only the user's own words (quick commands), never a locked phone's headset; the conversation then stays on the phone.
        val block = runner.substring(journal - 200, journal + 600)
        assertTrue(block.contains("quickOn && !com.phoneuse.voice.headset.LockedHandsFree.isActive"))
        assertTrue(block.contains("chats.markThirdPartySeen(id)"))
        assertTrue(block.contains("ModelSwitch.ranLocal(chats, id)"))
    }
}
