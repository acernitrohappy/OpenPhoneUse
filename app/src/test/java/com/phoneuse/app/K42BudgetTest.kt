package com.phoneuse.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.phoneuse.agent.ModelFault
import com.phoneuse.auth.PlanAuth
import com.phoneuse.auth.PlanTokenClient
import com.phoneuse.auth.SettingsPlanStore
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.PromptStyle
import com.phoneuse.pc.PcPairing
import com.phoneuse.privacy.CloudBudget
import com.phoneuse.privacy.HybridBrain
import com.phoneuse.privacy.RunPlace
import com.phoneuse.security.SecretBox
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * GOLOS K42, the owner's additions: the limit of cloud tasks a day and a month (20 / 200 by default) with the tokens the
 * provider reported; no internet: no cloud offered and the computer gets at most 3 s; no provider: no question.
 */
class K42BudgetTest {
    private class MemoryPrefs : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        private val lock = Mutex()
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            lock.withLock { transform(state.value).also { state.value = it } }
    }

    private val box = object : SecretBox {
        override fun seal(plain: String) = plain
        override fun open(sealed: String): String? = sealed
    }
    private val settings = SettingsStore(MemoryPrefs(), box)
    private val before = Lang.current

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
        HybridCloud.debugCloud = null
    }

    private val task = "Открой настройки и найди раздел «Батарея»"
    private val circled = HybridBrain.Ended(RunPlace.PHONE, cancelled = false, completed = false, fault = ModelFault.CIRCLING)
    private val day = LocalDate.of(2026, 12, 4)

    @Test fun theLimitsAreTwentyADayAndTwoHundredAMonthByDefault() = runTest {
        assertEquals(20, settings.cloudDayLimit.first())
        assertEquals(200, settings.cloudMonthLimit.first())
        assertEquals(CloudBudget.Usage(), settings.cloudUsage.first())
        settings.setCloudDayLimit(50)
        settings.setCloudMonthLimit(500)
        assertEquals(50, settings.cloudDayLimit.first())
        assertEquals(500, settings.cloudMonthLimit.first())
        assertEquals(50, CloudBudget.next(CloudBudget.DAY_OPTIONS, 20))
        assertEquals(5, CloudBudget.next(CloudBudget.DAY_OPTIONS, 100))
    }

    @Test fun everyCloudTaskAndTheReportedTokensAreCountedPerDayAndMonth() = runTest {
        repeat(3) { settings.addCloudTask(day) }
        settings.addCloudTokens(1200, day)
        settings.addCloudTokens(0, day)
        val u = settings.cloudUsage.first()
        assertEquals(3, u.on(day).dayTasks)
        assertEquals(3, u.on(day).monthTasks)
        assertEquals(1200L, u.on(day).monthTokens)
        assertEquals(3, settings.cloudTasks.first())
        // The next day starts from zero, the month goes on; the next month starts from zero.
        assertEquals(0, u.on(day.plusDays(1)).dayTasks)
        assertEquals(3, u.on(day.plusDays(1)).monthTasks)
        assertEquals(0, u.on(LocalDate.of(2027, 1, 2)).monthTasks)
        assertEquals(0L, u.on(LocalDate.of(2027, 1, 2)).monthTokens)
        assertEquals("Сегодня 3 из 20 · в этом месяце 3 из 200 · токенов: 1200", CloudBudget.summary(u, day, 20, 200))
    }

    @Test fun aReachedLimitStopsTheOfferAndTheResultSaysSo() {
        var u = CloudBudget.Usage()
        repeat(19) { u = u.plusTask(day) }
        assertEquals(CloudBudget.State.OK, CloudBudget.state(u, day, 20, 200))
        u = u.plusTask(day)
        assertEquals(CloudBudget.State.DAY, CloudBudget.state(u, day, 20, 200))
        assertEquals(CloudBudget.State.OK, CloudBudget.state(u, day.plusDays(1), 20, 200))
        assertEquals(CloudBudget.State.MONTH, CloudBudget.state(u, day.plusDays(1), 20, 20))
        assertEquals(HybridBrain.Offer.LIMIT, HybridBrain.decide(true, true, task, circled, cloudReady = true, budget = CloudBudget.State.DAY))
        assertEquals(HybridBrain.Offer.LIMIT, HybridBrain.decide(true, true, task, circled, cloudReady = true, budget = CloudBudget.State.MONTH))
        assertEquals("Лимит облака на сегодня исчерпан.", CloudBudget.reached(CloudBudget.State.DAY))
        assertEquals("Лимит облака на этот месяц исчерпан.", CloudBudget.reached(CloudBudget.State.MONTH))
        assertNull(CloudBudget.reached(CloudBudget.State.OK))
        // The runner reads the limits before it asks, and never asks past them.
        val runner = File(listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }, "com/phoneuse/app/AgentRunner.kt").readText()
        val hybrid = runner.substring(runner.indexOf("private suspend fun hybridCloudRun("), runner.indexOf("private suspend fun keepLocalPart("))
        assertTrue(hybrid.indexOf("CloudBudget.state(") in 0 until hybrid.indexOf("HybridBrain.ask("))
        assertTrue(hybrid.contains("if (decision != HybridBrain.Offer.ASK || offer == null) return null"))
    }

    @Test fun withoutInternetTheCloudIsNotOffered() {
        assertEquals(HybridBrain.Offer.OFFLINE, HybridBrain.decide(true, true, task, circled, cloudReady = true, online = false))
        assertEquals("Нет интернета: облако не предлагалось.", HybridBrain.OFFLINE_NOTE)
        assertEquals(HybridBrain.Offer.ASK, HybridBrain.decide(true, true, task, circled, cloudReady = true, online = true))
    }

    @Test fun theComputerGetsAtMostThreeSecondsThenThePhone() = runTest {
        val pairing = PcPairing("https://192.168.1.20:11500/", "ABCDEFGHJKLMNPQRSTUV", "ab".repeat(32), "qwen3:8b")
        val slow = PcBrain.within(HybridBrain.PC_WAIT_MS) { delay(60_000); true }
        assertFalse(slow(pairing))
        assertEquals(3_000L, currentTime)
        val phone = StandInCloud { error("never") }
        val notices = mutableListOf<String>()
        val c = PcBrain.choose(pairing.copy(enabled = true), true, phone, PromptStyle.COMPACT, com.phoneuse.pc.PcLink(OkHttpClient()), slow) { notices += it }
        assertSame(phone, c.backend)
        // K80: this stand-in is not the phone's model (and the phone has none here): the line does not say "on the phone".
        assertEquals(PcBrain.UNREACHABLE_OWN, c.notice)
        // A quick answer still goes to the computer.
        assertTrue(PcBrain.within(HybridBrain.PC_WAIT_MS) { delay(500); true }(pairing))
        // The runner: no network at all goes straight to the phone; otherwise the computer gets 3 s in the hybrid brain.
        val runner = File(listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }, "com/phoneuse/app/AgentRunner.kt").readText()
        assertTrue(runner.contains("if (hybrid && !Network.any(context)) return own"))
        // K80: every brain gives the computer at most 3 s now (then the phone's own model), not only the hybrid one.
        assertTrue(runner.contains("PcBrain.forRun(settings, http, own, HybridBrain.PC_WAIT_MS, phoneModel)"))
    }

    @Test fun withoutAProviderThereIsNothingToOfferAndNoKeyIsNeededHere() = runTest {
        val planAuth = PlanAuth(SettingsPlanStore(settings), PlanTokenClient(OkHttpClient()))
        HybridCloud.debugCloud = null
        assertNull(HybridCloud.provider(settings, planAuth))
        assertNull(HybridCloud.configured(settings))
        assertEquals(HybridBrain.Offer.SUGGEST_SETUP, HybridBrain.decide(true, true, task, circled, cloudReady = false))
        // The hybrid setting is off until the owner chooses "Auto (hybrid)"; the yes never turns "Allow the cloud model" on.
        assertFalse(settings.brainHybrid.first())
        assertFalse(settings.cloudAllowed.first())
        settings.setBrainHybrid(true)
        assertTrue(HybridCloud.active(settings.brainHybrid.first(), settings.authMode.first()))
        assertFalse(settings.cloudAllowed.first())
    }
}
