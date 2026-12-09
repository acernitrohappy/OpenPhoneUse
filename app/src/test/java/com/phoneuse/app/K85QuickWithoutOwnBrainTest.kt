package com.phoneuse.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GOLOS K85: brain «Мой компьютер» with only GOLOS PC paired has no own backend; a quick request («сколько памяти»)
 * skipped the computer and failed with «Модель на компьютере не настроена». The computer is asked when there is no own one.
 */
class K85QuickWithoutOwnBrainTest {
    private fun source(): String {
        val candidates = listOf("src/main/java/com/phoneuse/app/AgentRunner.kt", "app/src/main/java/com/phoneuse/app/AgentRunner.kt")
        return candidates.map(::File).first { it.isFile }.readText()
    }

    @Test
    fun aQuickRequestSkipsTheComputerOnlyWhenThePhoneHasItsOwnBrain() {
        assertTrue(source().contains("if (own != null && QuickRun.likely(quickOn, text)) own else pcOrOwn(st, own)"))
    }
}
