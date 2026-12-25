package com.phoneuse.voice.conversation

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K66: the conversation speaks Russian when the app does; every line has words. */
class ConversationTextTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun device() = Lang.choose(null)

    @Test fun `the question about a new task, in Russian`() {
        assertEquals(
            "Задача ещё идёт. Сначала закончить её, отменить ради новой или добавить это к ней?",
            ConversationText.line(ConversationLine.ASK_FINISH_OR_CANCEL),
        )
        assertEquals("Скажите: закончить, отменить или добавить.", ConversationText.line(ConversationLine.ASK_AGAIN))
        assertEquals("Остановлено.", ConversationText.line(ConversationLine.STOPPED))
    }

    @Test fun `every line and status is translated`() {
        for (l in ConversationLine.entries) {
            val text = ConversationText.line(l)
            assertTrue("$l: $text", text.isNotBlank() && text.any { it in 'а'..'я' || it in 'А'..'Я' })
        }
        assertEquals("Перебить и сказать", ConversationText.action(ConversationPhase.SPEAKING, listening = false))
        assertEquals("Закончить разговор", ConversationText.END)
        assertEquals("Отвечаю…", ConversationText.status(ConversationPhase.SPEAKING, listening = false))
    }
}
