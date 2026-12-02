package com.phoneuse.app

import com.phoneuse.digest.DigestTestData
import com.phoneuse.digest.DigestTestData.WA
import com.phoneuse.digest.DigestTestData.at
import com.phoneuse.digest.DigestTestData.chat
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FullWipeTest {
    @Test fun everyPartRunsAndFailuresAreReported() = runTest {
        // One broken store never keeps the rest, and the result says what could not be wiped.
        val ran = mutableListOf<String>()
        val failed = FullWipe.runParts(
            listOf(
                "대화" to { ran += "대화" },
                "기억" to { throw IllegalStateException("disk") },
                "루틴" to { ran += "루틴" },
            ),
        )
        assertEquals(listOf("대화", "루틴"), ran)
        assertEquals(listOf("기억"), failed)
        assertEquals("모든 대화와 기억을 지웠어요", FullWipe.resultText(emptyList()))
        assertEquals("일부를 지우지 못했어요: 기억, 루틴", FullWipe.resultText(listOf("기억", "루틴")))
    }

    @Test fun theDailyReportJournalIsWipedToo() = runTest {
        // K08-4: digest.db's messages go with everything else.
        val journal = DigestTestData.journal()
        journal.record(chat(WA, "WhatsApp", "k1", "Иван", Triple("Иван", "Где документы?", at(9))))
        assertEquals(1, journal.between(0, Long.MAX_VALUE).size)
        val part = FullWipe.digestPart { journal }
        assertEquals("하루 보고 기록", part.first)
        assertEquals(emptyList<String>(), FullWipe.runParts(listOf(part)))
        assertTrue(journal.between(0, Long.MAX_VALUE).isEmpty())
        // And the real wipe runs that part, on the app's one journal.
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val wipe = File(dir, "com/phoneuse/app/FullWipe.kt").readText()
        assertTrue(wipe.contains("digestPart { DigestDb.journal(app) },"))
    }
}
