package com.phoneuse.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelException
import com.phoneuse.model.ModelFailure
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.ToolSpec
import com.phoneuse.model.promptStyle
import com.phoneuse.pc.PcLink
import com.phoneuse.pc.PcPairing
import com.phoneuse.privacy.PrivacyPolicy
import com.phoneuse.security.SecretBox
import com.phoneuse.ui.settings.PcBrainText
import com.phoneuse.pc.PcCheck
import com.phoneuse.pc.PcPairResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * GOLOS K37 (K2): the computer is an extra, never a requirement. A task goes to it only when it is paired, on, allowed
 * by privacy and answering; otherwise to the phone's model with a line why; a computer that stops answering mid-task
 * hands the rest to the phone's model.
 */
class PcBackendTest {
    private val pairing = PcPairing("https://192.168.1.20:11500/", "ABCDEFGHJKLMNPQRSTUV", "ab".repeat(32), "qwen3:8b")
    private val link = PcLink(OkHttpClient())

    private class Fixed(val answer: String) : ModelClient {
        var calls = 0
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            return ModelTurn(answer, emptyList(), null)
        }
    }

    private class Failing(val e: ModelException) : ModelClient {
        var calls = 0
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            calls++
            throw e
        }
    }

    private class FakeLocal(val model: ModelClient) : LocalModelSource {
        override fun installed() = true
        override fun client(screenshots: Boolean) = model
    }

    private val phoneModel = Fixed("phone")
    private val phone = ModelBackend.Local(FakeLocal(phoneModel), screenshots = false)

    private suspend fun choose(
        p: PcPairing? = pairing,
        cloud: Boolean = true,
        reachable: Boolean = true,
        phoneBackend: ModelBackend? = phone,
    ) = PcBrain.choose(p, cloud, phoneBackend, PromptStyle.COMPACT, link, { reachable }) {}

    @Test fun notPairedOrSwitchedOffIsThePhoneAsBefore() = runBlocking {
        assertEquals(PcBrain.Choice(phone, null), choose(p = null))
        assertEquals(PcBrain.Choice(phone, null), choose(p = pairing.copy(enabled = false)))
        assertEquals(PcBrain.Choice(phone, null), choose(p = pairing.copy(pin = "")))
    }

    @Test fun anUnreachableComputerFallsBackToThePhoneWithALine() = runBlocking {
        val c = choose(reachable = false)
        assertSame(phone, c.backend)
        assertEquals(PcBrain.UNREACHABLE, c.notice)
        // No phone model either: nothing to run on, the line still says why.
        assertEquals(PcBrain.Choice(null, PcBrain.UNREACHABLE), choose(reachable = false, phoneBackend = null))
    }

    @Test fun privacyOffKeepsTasksOffTheComputer() = runBlocking {
        var asked = false
        val c = PcBrain.choose(pairing, false, phone, PromptStyle.COMPACT, link, { asked = true; true }) {}
        assertSame(phone, c.backend)
        assertEquals(PcBrain.CLOUD_OFF, c.notice)
        assertFalse("the computer is not even asked", asked)
    }

    @Test fun aReachableComputerIsTheBackendAndCountsAsAServerForPrivacy() = runBlocking {
        val c = choose()
        val b = c.backend as PcBackend
        assertNull(c.notice)
        assertEquals(AuthMode.COMPATIBLE, b.mode)
        assertFalse(PrivacyPolicy.isLocal(b.mode))
        assertEquals("cloud switch off: refused as for any server", PrivacyPolicy.CLOUD_OFF, PrivacyPolicy.refusal(b.mode, cloudAllowed = false))
        assertNull("background work never goes to the computer", PrivacyPolicy.background(b))
        assertEquals(PromptStyle.COMPACT, b.promptStyle)
        assertNull(b.lightModel)
        assertEquals(PromptStyle.COMPACT, b.client(com.phoneuse.model.ModelOptions("m", false, "low"), OkHttpClient()).promptStyle)
    }

    @Test fun midTaskTheRestGoesToThePhone() = runBlocking {
        val pc = Failing(ModelException(null, "Network error: timeout", failure = ModelFailure.NETWORK))
        var notices = 0
        val c = PcFallbackClient(pc, { phoneModel }, PromptStyle.COMPACT) { notices++ }
        assertEquals("phone", c.next("s", listOf(InputItem.UserText("x")), emptyList()) {}.text)
        assertEquals("phone", c.next("s", listOf(InputItem.UserText("y")), emptyList()) {}.text)
        assertEquals("the computer is not asked again in this task", 1, pc.calls)
        assertEquals(2, phoneModel.calls)
        assertEquals(1, notices)
        assertTrue(c.switched)
    }

    @Test fun ollamaGoneBehindTheBridgeAlsoFallsBack() = runBlocking {
        for (status in listOf(502, 503, 504)) {
            val c = PcFallbackClient(Failing(ModelException(status, "Ollama is not running")), { Fixed("phone") }, PromptStyle.COMPACT) {}
            assertEquals("phone", c.next("s", emptyList(), emptyList()) {}.text)
        }
    }

    @Test fun theComputersOwnAnswersAreNotHidden() = runBlocking {
        val cases = listOf(
            ModelException(401, "refused the code"),
            ModelException(400, "model does not support tools"),
            ModelException(null, "stream ended early", failure = ModelFailure.STREAM_ENDED),
            ModelException(null, "Network error", afterOutput = true, failure = ModelFailure.NETWORK),
        )
        for (e in cases) {
            val phoneAsked = Fixed("phone")
            val c = PcFallbackClient(Failing(e), { phoneAsked }, PromptStyle.COMPACT) {}
            try {
                c.next("s", emptyList(), emptyList()) {}
                fail("${e.message} was hidden")
            } catch (got: ModelException) {
                assertSame(e, got)
            }
            assertEquals(0, phoneAsked.calls)
        }
        // No phone model: the computer's error is the answer.
        val e = ModelException(null, "Network error", failure = ModelFailure.NETWORK)
        try {
            PcFallbackClient(Failing(e), null, PromptStyle.COMPACT) {}.next("s", emptyList(), emptyList()) {}
            fail()
        } catch (got: ModelException) {
            assertSame(e, got)
        }
    }

    @Test fun midTaskFallbackOnlyToTheModelOnThePhone() = runBlocking {
        // The settings chose a cloud provider: a task that started on the computer does not move there silently.
        val cloud = ModelBackend.Chat(AuthMode.GROK, ModelProviders.endpoint(AuthMode.GROK)!!, "key")
        val nobody = pairing.copy(base = "https://127.0.0.1:1/") // nothing listens there: a network error at once
        val b = PcBackend(nobody, link, cloud, PromptStyle.COMPACT) {}
        val client = b.client(com.phoneuse.model.ModelOptions("m", false, "low"), OkHttpClient())
        try {
            client.next("s", emptyList(), emptyList()) {}
            fail("no fallback expected")
        } catch (e: ModelException) {
            assertFalse((client as PcFallbackClient).switched)
        }
    }

    @Test fun thePairingIsKeptSealedAndReadBack() = runBlocking {
        val sealedBy = mutableListOf<String>()
        val box = object : SecretBox {
            override fun seal(plain: String): String = ("sealed:" + plain.reversed()).also { sealedBy += plain }
            override fun open(sealed: String): String? = sealed.removePrefix("sealed:").reversed()
        }
        val settings = SettingsStore(MemoryPrefs(), box)
        assertNull(PcBrain.load(settings))
        PcBrain.save(settings, pairing)
        assertEquals(pairing, PcBrain.load(settings))
        assertTrue("the code went through the Keystore box", sealedBy.single().contains(pairing.code))
        // Not paired (nothing stored): the task's backend is the settings' own, untouched.
        PcBrain.save(settings, null)
        assertSame(phone, PcBrain.forRun(settings, OkHttpClient(), phone) { fail("no notice") })
    }

    @Test fun theScreenSaysWhatHappened() {
        val before = com.phoneuse.i18n.Lang.current
        com.phoneuse.i18n.Lang.current = com.phoneuse.i18n.AppLanguage.ENGLISH
        try {
            screenLines()
        } finally {
            com.phoneuse.i18n.Lang.current = before
        }
    }

    private fun screenLines() {
        assertEquals(PcBrainText.check(PcCheck(reachable = false)), PcBrainText.pair(PcPairResult.Unreachable("x")))
        assertTrue(PcBrainText.check(PcCheck(true, answered = true, toolCalled = true, millis = 1500)).contains("Tools: supported"))
        assertTrue(PcBrainText.check(PcCheck(true, answered = true, toolsDeclared = false)).contains("qwen3:8b"))
        assertTrue(PcBrainText.check(PcCheck(true, wrongCode = true)).contains("new code"))
        assertTrue(PcBrainText.pair(PcPairResult.Paired(pairing, null)).contains("192.168.1.20:11500"))
    }

    @Test fun twoNoticesShowOnePerLine() {
        assertNull(PcBrain.join(null, null))
        assertEquals("a", PcBrain.join(null, "a"))
        assertEquals("a\nb", PcBrain.join("a", "b"))
        assertEquals("a", PcBrain.join("a", "a"))
    }

    private class MemoryPrefs : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        private val lock = Mutex()
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            lock.withLock { transform(state.value).also { state.value = it } }
    }
}
