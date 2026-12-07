package com.phoneuse.diagnostics

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

/**
 * GOLOS K53, «S5 со зрением»: the sandbox gives the model a one-colour picture of the whole screen (1080×2400, made in
 * code), the report says so, and a run the app did not survive is told at the next opening of the self-check.
 */
class K53SandboxVisionTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    @Test fun theSyntheticPictureIsAOneColourScreen() {
        val png = SandboxDevice.solidPng(SandboxDevice.WIDTH, SandboxDevice.HEIGHT)
        val img = ImageIO.read(ByteArrayInputStream(png))
        assertEquals(1080, img.width)
        assertEquals(2400, img.height)
        for ((x, y) in listOf(0 to 0, 539 to 1200, 1079 to 2399)) assertEquals(SandboxDevice.SCREEN_RGB, img.getRGB(x, y) and 0xFFFFFF)
        // Small: one colour compresses to a few kilobytes.
        assertTrue("${png.size} bytes", png.size < 64 * 1024)
    }

    @Test fun theSandboxGivesThePictureItWasMadeWith() = runBlocking {
        val png = SandboxDevice.solidPng(16, 32)
        assertTrue(SandboxDevice(png).screenshot()!!.contentEquals(png))
        // The usual S5 keeps its 8×8 blank.
        assertTrue(SandboxDevice().screenshot()!!.contentEquals(SandboxDevice.BLANK))
    }

    private fun outcome(backend: String?, vision: Boolean) = ModelSandbox.Outcome(
        steps = listOf(ModelSandbox.Step(9_800, 2_000, empty = false, reply = ModelSandbox.Reply.FINISH)),
        answer = "Android 14", failure = null, timedOut = false, actions = 3, contextTokens = 4096, memoryPeakMb = 1531, pssMb = 1400,
        backend = backend, visionRun = vision,
    )

    @Test fun theReportSaysTheRunHadVision() {
        val r = ModelSandbox.result(outcome("GPU + vision", vision = true), 39_000)
        val texts = r.lines.map { it.text }
        assertTrue(texts.toString(), texts.any { it.startsWith("Прогон со зрением") && it.contains("1080×2400") && it.contains("не экран телефона") })
        assertFalse(texts.toString(), texts.any { it.contains("Зрение не загрузилось") })
        // The vision part did not load: the picture was not checked, and the report says so.
        val noVision = ModelSandbox.result(outcome("GPU", vision = true), 39_000)
        val warn = noVision.lines.first { it.text.contains("Зрение не загрузилось") }
        assertEquals(CheckMark.WARN, warn.mark)
        // The usual S5 has no such lines.
        val usual = ModelSandbox.result(outcome("GPU", vision = false), 39_000)
        assertFalse(usual.lines.any { it.text.contains("зрени", ignoreCase = true) })
    }

    @Test fun aRunWithVisionTheAppDidNotSurviveIsToldAtTheNextOpening() {
        val line = SelfCheckText.stepName(Scenario.MODEL, vision = true)
        assertEquals(Scenario.MODEL to true, SelfCheckText.parseStep(line))
        assertEquals("S5 со зрением: приложение закрылось (сбой на картинке).", SelfCheckText.stopNote(Scenario.MODEL, vision = true))
        // The usual step journal (0.6.11 and the other scenarios) reads as before.
        assertEquals(Scenario.MODEL to false, SelfCheckText.parseStep("MODEL\n"))
        assertEquals(Scenario.TELEGRAM to false, SelfCheckText.parseStep(SelfCheckText.stepName(Scenario.TELEGRAM, vision = false)))
        assertEquals(SelfCheckText.previousStop(Scenario.MODEL), SelfCheckText.stopNote(Scenario.MODEL, vision = false))
        assertNull(SelfCheckText.parseStep("NOPE"))
        assertTrue(SelfCheckText.visionModelSub.contains("Может закрыть приложение"))
        assertEquals("S5 со зрением", SelfCheckText.visionModel)
    }
}
