package com.phoneuse.app

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.PromptStyle
import com.phoneuse.model.ToolSpec
import com.phoneuse.pc.PcLink
import com.phoneuse.pc.PcPairing
import com.phoneuse.privacy.PrivacyPolicy
import com.phoneuse.ui.settings.PcBrainText
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K80: the chosen computer does not answer (~3 s) → the task goes on the phone's own model with one line, never
 * to a cloud because of the computer; and the texts of "Trust my computer".
 */
class K80PcFallbackTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private val pairing = PcPairing("https://192.168.1.20:11500/", "ABCDEFGHJKLMNPQRSTUV", "ab".repeat(32), "qwen2.5:7b")
    private val link = PcLink(OkHttpClient())

    private class Never : ModelClient {
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn =
            error("never called")
    }

    private class OnPhone : LocalModelSource {
        override fun installed() = true
        override fun client(screenshots: Boolean): ModelClient = Never()
    }

    private val phone = ModelBackend.Local(OnPhone(), screenshots = false)
    private val cloud = StandInCloud { Never() }

    private suspend fun choose(own: ModelBackend?, phoneModel: ModelBackend?, reachable: Boolean) =
        PcBrain.choose(pairing, true, own, PromptStyle.COMPACT, link, { reachable }, phoneModel) {}

    @Test fun anUnreachableComputerGoesToThePhoneNotTheCloud() = runBlocking {
        // "My computer" chosen (the settings' own brain is a server or a cloud), the phone has its model: the phone.
        val c = choose(own = cloud, phoneModel = phone, reachable = false)
        assertSame(phone, c.backend)
        assertEquals(PcBrain.UNREACHABLE, c.notice)
        assertEquals("Компьютер недоступен — делаю на телефоне.", c.notice)
        assertSame(phone, choose(own = null, phoneModel = phone, reachable = false).backend)
        // The phone's model chosen anyway: that one.
        assertSame(phone, choose(own = phone, phoneModel = null, reachable = false).backend)
        // A cloud "phone model" is not one: never taken for the fallback.
        assertSame(cloud, choose(own = cloud, phoneModel = cloud, reachable = false).backend)
        // No model on the phone at all: the owner's own brain, and the line does not claim the phone.
        val own = choose(own = cloud, phoneModel = null, reachable = false)
        assertSame(cloud, own.backend)
        assertEquals("Компьютер недоступен.", own.notice)
    }

    @Test fun aReachableComputerHandsTheRestOfATaskToThePhonesModel() = runBlocking {
        val b = choose(own = cloud, phoneModel = phone, reachable = true).backend as PcBackend
        assertSame("mid-task fallback is the phone's model, not the cloud", phone, b.phone)
        assertTrue(PrivacyPolicy.isLocal(b.phone!!.mode))
        // At most 3 s for the computer in every brain (AgentRunner.pcOrOwn).
        assertEquals(3_000L, com.phoneuse.privacy.HybridBrain.PC_WAIT_MS)
    }

    @Test fun theTrustTextsSayWhatGoesToTheComputer() {
        assertEquals("Доверять этому компьютеру: передавать ему содержимое экрана без вопроса каждый раз?", PcBrainText.TRUST_QUESTION)
        assertEquals("Доверять моему компьютеру", PcBrainText.TRUST_SWITCH)
        assertEquals("Да, доверять", PcBrainText.TRUST_YES)
        assertEquals("Нет, спрашивать каждый раз", PcBrainText.TRUST_NO)
        for (s in listOf(PcBrainText.TRUST_QUESTION, PcBrainText.TRUST_DETAILS, PcBrainText.SCREEN_NOTE_PC, PcBrainText.trustSubtitle(true), PcBrainText.trustSubtitle(false))) {
            assertFalse(s, s.contains("облачн"))
        }
        assertTrue(PcBrainText.SCREEN_NOTE_PC.startsWith("Мой компьютер:"))
        assertTrue(PcBrainText.TRUST_DETAILS.contains("банковские"))
        assertTrue(PcBrainText.TRUST_DETAILS.contains("подтверждаются каждый раз"))
    }
}
