package com.phoneuse.model.local

import com.phoneuse.crash.EngineVerdict
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

/**
 * GOLOS K53: a native crash on a step with a picture of the screen turns vision off (as K52 does after a crash on the
 * GPU with vision) and Settings says why, with a hand-only «Включить снова»; the step's picture is marked before it goes
 * to the engine; without vision the model is never told to look at a picture.
 */
class K53VisionPolicyTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private val gpuVision = LocalAccel.Attempt(gpu = true, vision = true)
    private val gpu = LocalAccel.Attempt(gpu = true, vision = false)

    // ---- the policy ----------------------------------------------------------------------------------------------

    @Test fun aCrashOnAPictureTurnsVisionOffAndSettingsSaysWhy() {
        val s = LocalAccel.after(LocalAccel.State(), EngineVerdict.IMAGE_CRASH)
        assertEquals(listOf(gpu), LocalAccel.attempts(s))
        assertTrue(s.fallback && s.visionCrash)
        assertEquals(LocalAccel.Notice.NO_VISION_IMAGE, s.notice)
        assertTrue(LocalAccel.visionOff(s))
        assertEquals("Зрение отключено: модель падала на картинке экрана на этом телефоне.", LocalAccel.stateText(s))
        assertEquals("Включить снова", LocalAccel.visionOnAgain)
        assertTrue(LocalAccel.visionOnWarning, LocalAccel.visionOnWarning.contains("закрыть приложение"))
        assertTrue(LocalAccel.noticeText(LocalAccel.Notice.NO_VISION_IMAGE).contains("списком элементов"))
        // Never the CPU by itself.
        assertFalse(LocalAccel.attempts(s).any { !it.gpu })
        // «Включить снова» is the owner's «Авто» again: vision back, the protection starts over.
        val again = LocalAccel.chosen(s, Accelerator.AUTO)
        assertEquals(listOf(gpuVision, gpu), LocalAccel.attempts(again))
        assertFalse(LocalAccel.visionOff(again))
        assertFalse(again.visionCrash)
    }

    @Test fun anOrdinaryGpuCrashIsNotCalledACrashOnAPicture() {
        val s = LocalAccel.after(LocalAccel.State(), EngineVerdict.GPU_CRASH)
        assertEquals(listOf(gpu), LocalAccel.attempts(s))
        assertFalse(s.visionCrash)
        assertFalse(LocalAccel.visionOff(s))
        assertFalse(LocalAccel.stateText(s).contains("Зрение отключено"))
    }

    @Test fun aForcedGpuStaysAndAFurtherCrashCountsAsK52() {
        // The owner's «GPU» is kept as set (K52), whatever the crash.
        val forced = LocalAccel.State(Accelerator.GPU)
        assertEquals(forced, LocalAccel.after(forced, EngineVerdict.IMAGE_CRASH))
        // Vision already off: a later crash on the GPU without vision goes on as K52 (the hybrid suggestion once).
        val off = LocalAccel.after(LocalAccel.State(), EngineVerdict.IMAGE_CRASH).copy(notice = null)
        val next = LocalAccel.after(off, EngineVerdict.IMAGE_CRASH)
        assertEquals(LocalAccel.Notice.HYBRID, next.notice)
        assertEquals(listOf(gpu), LocalAccel.attempts(next))
    }

    @Test fun theReasonIsKeptInTheModelsSettingsFile() {
        val dir: File = Files.createTempDirectory("k53").toFile().apply { deleteOnExit() }
        val files = LocalModelFiles(dir)
        files.saveAccel(LocalAccel.after(LocalAccel.State(), EngineVerdict.IMAGE_CRASH))
        assertTrue(LocalAccel.visionOff(files.accel()))
        files.setAccelerator(Accelerator.AUTO)
        assertFalse(LocalAccel.visionOff(files.accel()))
        // The «first frame» is per app version.
        assertFalse(files.visionProven(611))
        files.setVisionProven(611)
        assertTrue(files.visionProven(611))
        assertFalse(files.visionProven(612))
    }

    // ---- the picture's mark --------------------------------------------------------------------------------------

    private class Engine(
        override val supportsImages: Boolean,
        val events: MutableList<String> = ArrayList(),
        val fail: Throwable? = null,
    ) : LocalEngine {
        val systems = ArrayList<String>()

        fun log(e: String) { events += e }

        override fun open(system: String, tools: List<LocalToolSpec>, history: List<LocalMessage>): LocalSession {
            systems += system
            return object : LocalSession {
                override suspend fun send(message: LocalMessage, onText: (String) -> Unit): LocalReply {
                    log("send:" + ((message as? LocalMessage.User)?.images?.size ?: 0))
                    fail?.let { throw it }
                    return LocalReply("ok", emptyList())
                }

                override fun close() = Unit
            }
        }

        override fun close() = Unit
    }

    private class Marks(val events: MutableList<String>) : FrameMarks {
        override fun before() { events += "before" }
        override fun after(ok: Boolean) { events += "after:$ok" }
    }

    private val picture = InputItem.UserImage(Base64.getEncoder().encodeToString(byteArrayOf(-1, -40, -1, -32)))

    @Test fun thePictureIsMarkedBeforeItGoesToTheEngineAndClearedAfter() = runTest {
        val events = ArrayList<String>()
        val engine = Engine(true, events)
        LocalModelClient(LocalRuntime { engine }, images = true, frames = Marks(events))
            .next("sys", listOf(InputItem.UserText("look"), picture), emptyList())
        assertEquals(listOf("before", "send:1", "after:true"), events)
    }

    @Test fun aFailedStepWithAPictureIsClearedButNotProven() = runTest {
        val events = ArrayList<String>()
        val engine = Engine(true, events, fail = LocalEngineException("boom", retryable = true))
        try {
            LocalModelClient(LocalRuntime { engine }, images = true, frames = Marks(events))
                .next("sys", listOf(InputItem.UserText("look"), picture), emptyList())
            fail("expected an error")
        } catch (_: Exception) {
        }
        assertEquals(listOf("before", "send:1", "after:false"), events)
    }

    @Test fun noPictureNoMark() = runTest {
        // Text only, the «text only» setting, or an engine without its vision part: the mark is never touched.
        for ((vision, images) in listOf(true to false, false to true)) {
            val events = ArrayList<String>()
            LocalModelClient(LocalRuntime { Engine(vision, events) }, images = images, frames = Marks(events))
                .next("sys", listOf(InputItem.UserText("look"), picture), emptyList())
            assertEquals(listOf("send:0"), events)
        }
        val events = ArrayList<String>()
        LocalModelClient(LocalRuntime { Engine(true, events) }, images = true, frames = Marks(events))
            .next("sys", listOf(InputItem.UserText("hello")), emptyList())
        assertEquals(listOf("send:0"), events)
    }

    // ---- the prompt without vision -------------------------------------------------------------------------------

    /** The full prompt's screenshot rules as AgentPrompt words them (locked against the source below). */
    private val full = """
        Rules:
        - Every action result already includes the new screen.
        - Every screen comes twice: as the numbered element list and as a screenshot in which each element you can act on is outlined and tagged with its list number. Look at the screenshot first to understand the screen (layout, which control is which, what is selected, icons, images, charts, anything drawn), then act by the number of the element you mean. Read exact text and numbers from the list; where the list says nothing (drawn screens, unlabeled icons), trust the picture. If the tags hide something you need to read, call screenshot for a clean picture.
        - Persist: try the app's own search, another app, or a screenshot to see what the tree hides. Try at least three.
        - Before answering, make sure you actually tried the remaining ways (scroll, sort, other tabs, screenshot). An unchecked answer is half an answer.
        - Ways to change: search inside the app. If the text or numbers you need are not in the screen list (charts, finance and stock apps that draw their screens), read them from the screenshot.
    """.trimIndent()

    @Test fun withoutVisionTheModelIsNeverToldToLookAtAPicture() = runTest {
        val noVision = Engine(supportsImages = false)
        LocalModelClient(LocalRuntime { noVision }, images = true).next(full, listOf(InputItem.UserText("hi")), emptyList())
        val system = noVision.systems.single()
        for (bad in listOf("screenshot", "picture", "Look at")) assertFalse("«$bad» in: $system", system.contains(bad))
        assertTrue(system, system.contains(LocalPrompt.TEXT_ONLY_RULE))
        assertTrue(system, system.contains("- Every action result already includes the new screen."))
        // With vision the rules stay as written.
        val vision = Engine(supportsImages = true)
        LocalModelClient(LocalRuntime { vision }, images = true).next(full, listOf(InputItem.UserText("hi")), emptyList())
        assertEquals(full, vision.systems.single())
    }

    @Test fun theRuleTheTextOnlyPromptReplacesIsStillInAgentPrompt() {
        // Read from the source (AgentPrompt pulls in the whole agent): if its wording changes, textOnly must follow.
        val src = listOf("src/main/java/com/phoneuse/agent/AgentPrompt.kt", "app/src/main/java/com/phoneuse/agent/AgentPrompt.kt")
            .map(::File).firstOrNull { it.isFile }?.readText() ?: return
        assertTrue(src.contains(LocalPrompt.SCREENSHOT_RULE))
        for (line in src.lines().filter { it.contains("screenshot", ignoreCase = true) || it.contains("picture") }) {
            val after = LocalPrompt.textOnly(line)
            assertFalse("still about a picture: $after", after.contains("screenshot") || after.contains("picture"))
        }
    }

    @Test fun theCompactPromptAsksForNoPicture() {
        val src = listOf("src/main/java/com/phoneuse/agent/CompactPrompt.kt", "app/src/main/java/com/phoneuse/agent/CompactPrompt.kt")
            .map(::File).firstOrNull { it.isFile }?.readText() ?: return
        val rules = src.substringAfter("private fun rules(): String = \"\"\"").substringBefore("\"\"\".trimIndent()")
        assertTrue(rules.contains("How to work:"))
        for (bad in listOf("screenshot", "picture", "image", "look at")) assertFalse(bad, rules.contains(bad, ignoreCase = true))
    }
}
