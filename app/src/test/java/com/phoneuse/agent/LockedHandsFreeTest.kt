package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import com.phoneuse.voice.headset.LockedHandsFree
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K40-4 (security decision): a request from the headset button on a locked phone is only answered. Every tool that
 * would open, read or change something on the phone is refused before it touches the device; finish still works.
 */
class LockedHandsFreeTest {
    private val node = UiNode(
        windowId = 0, path = listOf(0), className = "android.widget.Button", text = "Отправить",
        contentDescription = null, hint = null, viewId = null,
        bounds = Bounds(100, 100, 300, 160), clickable = true, editable = false, password = false,
    )
    private val screen = ScreenSnapshot("com.app", 1080, 2400, listOf(node))

    private fun call(name: String, args: String) = InputItem.FunctionCall("c1", name, args)

    @After fun off() = LockedHandsFree.end()

    @Test fun `only finish and the phone's state are allowed while active`() {
        assertNull(LockedHandsFree.refusal("finish", active = true))
        assertNull(LockedHandsFree.refusal("device_status", active = true))
        for (tool in listOf("tap", "get_screen", "open_uri", "launch_app", "type_text", "call", "send_sms", "recall", "calendar_list", "ask_user", "set_volume", "remind_at")) {
            assertEquals(tool, LockedHandsFree.REFUSAL, LockedHandsFree.refusal(tool, active = true))
        }
        // Not active: nothing changes.
        assertNull(LockedHandsFree.refusal("tap", active = false))
    }

    @Test fun `the refusal tells the model to ask the user to unlock`() {
        assertTrue("unlock the phone" in LockedHandsFree.REFUSAL)
        assertTrue("only questions are answered" in LockedHandsFree.REFUSAL)
    }

    @Test fun `ToolExecutor refuses before the device is touched, then works again once the run ends`() = runTest {
        val dev = FakeDeviceController(listOf(screen))
        val ex = ToolExecutor(dev, FakeUserGate())
        LockedHandsFree.begin()
        for ((name, args) in listOf("tap" to """{"index":1}""", "get_screen" to "{}", "open_uri" to """{"uri":"tel:112"}""", "flashlight" to """{"on":true}""")) {
            val r = ex.execute(call(name, args), null)
            assertEquals(name, "ERROR: ${LockedHandsFree.REFUSAL}", r.output)
        }
        assertEquals(emptyList<String>(), dev.calls)
        val done = ex.execute(call("finish", """{"summary":"Разблокируйте телефон."}"""), null)
        assertEquals("Разблокируйте телефон.", done.finishedSummary)
        LockedHandsFree.end()
        val r = ex.execute(call("get_screen", "{}"), null)
        assertTrue(r.output, !r.output.startsWith("ERROR: LOCKED"))
        assertTrue(dev.calls.isNotEmpty())
    }

    @Test fun `the guard sits at the top of ToolExecutor's step, before any screen read`() {
        val src = listOf(File("src/main/java/com/phoneuse/agent/ToolExecutor.kt"), File("app/src/main/java/com/phoneuse/agent/ToolExecutor.kt"))
            .first { it.exists() }.readText()
        val inner = src.substringAfter("private suspend fun executeInner(")
        val guard = inner.indexOf("LockedHandsFree.refusal(call.name)")
        assertTrue("guard present", guard > 0)
        assertTrue("before the first screen use", guard < inner.indexOf("refresh()"))
        assertTrue("before parsing", guard < inner.indexOf("parseArgs("))
    }
}
