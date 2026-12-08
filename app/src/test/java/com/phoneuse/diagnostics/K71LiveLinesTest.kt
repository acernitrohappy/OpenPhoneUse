package com.phoneuse.diagnostics

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K71: S3 also counts live speech with recognition slips done without the model (only read, nothing runs). */
class K71LiveLinesTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
    }

    @Test fun everyLivePhraseOfS3IsDoneWithoutTheModel() {
        val (summary, lines) = SelfCheck.liveLines()
        assertEquals(SelfCheck.LIVE.size, lines.size)
        assertTrue(SelfCheck.LIVE.size in 10..15)
        assertTrue(lines.joinToString("\n") { it.text }, lines.all { it.mark == CheckMark.OK })
        assertTrue(summary, summary.startsWith("живые фразы без модели: ${SelfCheck.LIVE.size} из ${SelfCheck.LIVE.size}"))
        // The exact rules alone took only what they always took.
        assertTrue(lines.count { it.text.endsWith("точное правило") } < SelfCheck.LIVE.size / 2)
    }

    @Test fun theQuickPhrasesKeepTheirOwnLines() {
        val (_, lines) = SelfCheck.quickLines()
        assertEquals(SelfCheck.PHRASES.size, lines.size)
    }
}
