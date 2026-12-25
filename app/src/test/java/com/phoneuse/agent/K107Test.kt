package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K107, from the owner's phone 25.12.2026: the charge was 69%, a model's answer said 9%. */
class K107Test {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private val status = """{"battery":{"percent":69,"charging":false},"airplane_mode":true,"network":"none"}"""

    private fun check(answer: String) = ResultCheck.precheck(answer, true, RunEvidence().apply { tool("device_status", status, ok = true) }).verdict

    @Test fun aPercentageTheToolsDidNotGiveIsNotTold() {
        val wrong = check("Заряд телефона 9%. Включён режим полёта.")!!
        assertEquals(TaskStatus.PARTIAL, wrong.status)
        assertTrue(wrong.note.orEmpty(), "69%" in wrong.note.orEmpty())
        assertEquals(TaskStatus.PARTIAL, check("Осталось 6 процентов")!!.status)
        assertEquals(TaskStatus.COMPLETED, check("Заряд телефона 69%. Включён режим полёта.")!!.status)
        assertEquals(TaskStatus.COMPLETED, check("Включён режим полёта.")!!.status)
        assertNull(ResultCheck.otherPercent("Громкость 40 процентов", """{"volume":{"media":40}}"""))
    }

    @Test fun aGreetingIsNotPartOfTheRequest() {
        val spoken = { s: String -> com.phoneuse.agent.intent.Utterance.resolve(s, emptyList()).phrase }
        for (p in listOf("привет какой заряд батареи", "Привет, скажи, пожалуйста, сколько заряда на телефоне?", "добрый день сколько заряда"))
            assertEquals(p, StatusFact.BATTERY, (QuickIntent.parse(spoken(p)) as? QuickIntent.PhoneStatus)?.fact)
        assertEquals("маме", (QuickIntent.parse(spoken("привет позвони маме")) as? QuickIntent.Call)?.who)
        assertNull(QuickIntent.parse(spoken("привет")))
        assertNull(QuickIntent.parse(spoken("привет передай маме")) as? QuickIntent.Message)
    }
}
