package com.phoneuse.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K78: the local voice makes a reply sentence by sentence, without a callback from its native generate(). */
class K78SpeechPiecesTest {
    @Test fun sentencesStayWholeAndInOrder() {
        assertEquals(
            listOf("Открыл настройки.", "Версия Android 16!", "Что дальше?"),
            SherpaAudio.speechPieces("Открыл настройки. Версия Android 16!  Что дальше?"),
        )
        assertEquals(listOf("Первая строка", "Вторая"), SherpaAudio.speechPieces("Первая строка\n\nВторая"))
        assertEquals(emptyList<String>(), SherpaAudio.speechPieces("   "))
    }

    @Test fun aLongSentenceIsCutAtACommaOrASpaceNeverLosingWords() {
        val long = (1..60).joinToString(", ") { "слово$it" }
        val pieces = SherpaAudio.speechPieces(long, maxChars = 100)
        assertTrue(pieces.all { it.length <= 100 })
        assertEquals(long.replace(",", "").split(" "), pieces.joinToString(" ").replace(",", "").split(" ").filter { it.isNotBlank() })
    }

    @Test fun theReplyVoiceHasNoNativeCallback() {
        fun source(rel: String): String =
            listOf(java.io.File("src/main/java/com/phoneuse/$rel"), java.io.File("app/src/main/java/com/phoneuse/$rel"))
                .firstOrNull { it.exists() }?.readText() ?: error("$rel not found")
        for (f in listOf("voice/SherpaTextToSpeech.kt", "diagnostics/AndroidDiagnostics.kt", "diagnostics/AndroidVoiceLoopback.kt")) {
            val code = source(f)
            assertFalse(f, code.contains("generateWithConfigAndCallback"))
            assertTrue(f, code.contains("TTS_LOCK"))
        }
    }
}
