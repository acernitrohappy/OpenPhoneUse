package com.phoneuse.agent

import com.phoneuse.agent.ObserveGuard.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang

/**
 * GOLOS K54 (D8): the limit on reading the screen without acting ([ObserveGuard]). Field fact: «Открой настройки и
 * найди сведения о телефоне» from GOLOS's chat, dozens of get_screen calls, no action, the step limit.
 */
class K54ObserveGuardTest {
    // The texts below are checked in English (the app's default language may be Russian).
    private val before = Lang.current

    @Before fun english() {
        Lang.choose(AppLanguage.ENGLISH)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private val same = 42

    @Test fun theThresholdsAreTheCardsOnes() {
        assertEquals(3, ObserveGuard.HINT_AT)
        assertEquals(6, ObserveGuard.STOP_AT)
        assertEquals(setOf("get_screen", "screenshot", "wait"), ObserveGuard.OBSERVING)
    }

    @Test fun theThirdLookOnTheSameScreenGetsTheHintAndTheSixthStops() {
        val g = ObserveGuard()
        val verdicts = List(6) { g.record("get_screen", same) }
        assertEquals(listOf(Verdict.GO, Verdict.GO, Verdict.HINT, Verdict.HINT, Verdict.HINT, Verdict.STOP), verdicts)
        assertEquals(6, g.count)
    }

    @Test fun screenshotAndWaitCountAsLooksToo() {
        val g = ObserveGuard()
        val verdicts = listOf("get_screen", "wait", "screenshot", "wait", "get_screen", "screenshot").map { g.record(it, same) }
        assertEquals(Verdict.HINT, verdicts[2])
        assertEquals(Verdict.STOP, verdicts[5])
    }

    @Test fun anActionStartsTheCountAgain() {
        val g = ObserveGuard()
        repeat(5) { g.record("get_screen", same) }
        assertEquals(Verdict.GO, g.record("open_app", same))
        assertEquals(0, g.count)
        assertEquals(Verdict.GO, g.record("get_screen", same))
        assertEquals(Verdict.GO, g.record("get_screen", same))
        assertEquals(Verdict.HINT, g.record("get_screen", same))
        // A data tool the executor runs is not a look either.
        assertEquals(Verdict.GO, g.record("device_status", null))
        assertEquals(0, g.count)
        g.record("get_screen", same)
        assertEquals(1, g.count)
    }

    @Test fun aLookThatFindsANewScreenIsTheFirstLookAtIt() {
        val g = ObserveGuard()
        repeat(5) { g.record("get_screen", same) }
        // A screen that changed by itself (a page loaded): not a repeat.
        assertEquals(Verdict.GO, g.record("get_screen", same + 1))
        assertEquals(1, g.count)
        assertEquals(Verdict.GO, g.record("wait", same + 1))
        assertEquals(Verdict.HINT, g.record("get_screen", same + 1))
    }

    @Test fun thePlanAndMoreToolsNeitherCountNorReset() {
        val g = ObserveGuard()
        g.record("get_screen", same)
        g.record("get_screen", same)
        assertEquals(Verdict.GO, g.record("update_plan", null))
        assertEquals(Verdict.GO, g.record("more_tools", null))
        assertEquals(2, g.count)
        assertEquals(Verdict.HINT, g.record("get_screen", same))
        g.record("update_plan", null)
        g.record("get_screen", same)
        g.record("get_screen", same)
        assertEquals(Verdict.STOP, g.record("get_screen", same))
    }

    @Test fun aLookWithoutAScreenStillCounts() {
        val g = ObserveGuard()
        val verdicts = List(6) { g.record("get_screen", null) }
        assertEquals(Verdict.STOP, verdicts.last())
    }

    @Test fun theThresholdsAreConstantsOfTheGuard() {
        val g = ObserveGuard(hintAt = 2, stopAt = 3)
        assertEquals(listOf(Verdict.GO, Verdict.HINT, Verdict.STOP), List(3) { g.record("get_screen", same) })
    }

    @Test fun theHintTellsTheModelToActAndTheStopNoteTellsTheUserWhatHappened() {
        assertTrue(ObserveGuard.HINT.contains("has not changed"))
        assertTrue(ObserveGuard.HINT.contains("open_app") && ObserveGuard.HINT.contains("finish"))
        assertTrue(ObserveGuard.stopNote(false).contains("Nothing was done"))
        assertNotEquals(ObserveGuard.stopNote(false), ObserveGuard.stopNote(true))
        assertEquals(ModelFault.OBSERVE_LOOP, "observe_loop")
        assertTrue("the hybrid brain may offer the cloud for it", ModelFault.OBSERVE_LOOP in ModelFault.ALL)
    }
}
