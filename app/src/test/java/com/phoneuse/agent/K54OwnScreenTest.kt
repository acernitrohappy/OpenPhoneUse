package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K54 (D8): what get_screen gives the model while GOLOS's own chat is in front. Fact before K54: the tree had no app
 * (GOLOS's windows are never read) and only the status bar, so the model got «app: null» with the clock and the battery
 * (or, when the capture failed, «Screen capture failed. Call get_screen to check again»), and kept reading. Now it gets
 * [ToolExecutor.OWN_APP]: GOLOS's own screen, hidden, call open_app.
 */
class K54OwnScreenTest {
    private val statusBar = UiNode(
        windowId = 7, path = listOf(0), className = "android.widget.TextView", text = "12:31", contentDescription = null,
        hint = null, viewId = "com.android.systemui:id/clock", bounds = Bounds(0, 0, 200, 80),
    )

    /** GOLOS's chat in front, as AccessibilityTreeReader reads it: no package, the status bar only, ownAppInFront. */
    private val own = ScreenSnapshot(null, 1080, 2400, listOf(statusBar), systemWindowIds = setOf(7), ownAppInFront = true)

    /** A launch in progress: no package either, but not GOLOS (unchanged by K54). */
    private val noApp = ScreenSnapshot(null, 1080, 2400, listOf(statusBar), systemWindowIds = setOf(7))

    private fun call(name: String, args: String = "{}") = InputItem.FunctionCall("c-$name", name, args)

    @Test fun getScreenOnGolosOwnChatSaysSoAndNamesTheWayOut() = runTest {
        for (shots in listOf(true, false)) {
            val dev = FakeDeviceController(listOf(own))
            val r = ToolExecutor(dev, FakeUserGate(), screenshots = shots).execute(call("get_screen"), null)
            assertTrue(r.output, r.output.contains(ToolExecutor.OWN_APP))
            assertTrue(r.output, r.output.contains("app: ${ToolExecutor.OWN_APP_NAME}"))
            assertTrue(r.output, ToolExecutor.OWN_APP.contains("open_app"))
            assertFalse("no «app: null» to puzzle over", r.output.contains("app: null"))
            assertFalse("not «call get_screen again»", r.output.contains("Call get_screen to check again"))
            assertFalse("nothing of the screen", r.output.contains("12:31"))
            assertNull("no picture", r.screenshot)
            val screen = r.screen!!
            assertTrue(screen.captureBlocked)
            assertTrue(screen.elements.isEmpty())
            assertNull(screen.packageName)
            assertTrue(dev.calls.none { it == "screenshot()" })
        }
    }

    @Test fun theScreenshotToolAndTheFirstLookSayTheSame() = runTest {
        val ex = ToolExecutor(FakeDeviceController(listOf(own)), FakeUserGate(), screenshots = true)
        assertTrue(ex.execute(call("screenshot"), null).output.contains(ToolExecutor.OWN_APP))
        assertTrue(ex.observe().output.contains(ToolExecutor.OWN_APP))
    }

    @Test fun anActionAimedAtGolosOwnScreenIsRefusedWithTheSameWayOut() = runTest {
        val dev = FakeDeviceController(listOf(own))
        val ex = ToolExecutor(dev, FakeUserGate())
        val masked = ex.execute(call("get_screen"), null).screen
        for (action in listOf(call("tap", """{"index":1}"""), call("swipe", """{"x1":500,"y1":1500,"x2":500,"y2":500}"""))) {
            val r = ex.execute(action, masked)
            assertTrue(r.output, r.output.startsWith("STOPPED"))
            assertTrue(r.output, r.output.contains(ToolExecutor.OWN_APP))
            assertFalse(r.output, r.output.contains("Call get_screen to check again"))
        }
        assertTrue(dev.calls.toString(), dev.calls.none { it.startsWith("tap(") || it.startsWith("swipe(") })
    }

    @Test fun openAppFromGolosOwnScreenShowsTheApp() = runTest {
        val settings = ScreenSnapshot(
            "com.android.settings", 1080, 2400,
            listOf(UiNode(0, listOf(0), "android.widget.TextView", "О телефоне", null, null, null, Bounds(0, 300, 1080, 480), clickable = true)),
        )
        val dev = FakeDeviceController(listOf(own))
        dev.apps = listOf(AppInfo("com.android.settings", "Настройки"))
        dev.snapshotHook = { if (dev.calls.any { it.startsWith("launchApp(") }) settings else own }
        val ex = ToolExecutor(dev, FakeUserGate())
        val masked = ex.execute(call("get_screen"), null).screen
        val r = ex.execute(call("open_app", """{"name":"Настройки"}"""), masked)
        assertFalse(r.output, r.output.contains(ToolExecutor.OWN_APP))
        assertTrue(r.output, r.output.contains("О телефоне"))
        assertEquals("com.android.settings", r.screen?.packageName)
    }

    @Test fun aScreenWithoutAnAppThatIsNotGolosIsAsBefore() = runTest {
        val r = ToolExecutor(FakeDeviceController(listOf(noApp)), FakeUserGate()).execute(call("get_screen"), null)
        assertFalse(r.output, r.output.contains(ToolExecutor.OWN_APP))
    }

    @Test fun theCompactRulesSayToOpenTheAppFirst() {
        val rules = CompactPrompt.build("", memoryOn = false, autoRemember = false)
        assertTrue(rules.contains("call open_app first"))
        assertTrue(rules.contains("OWN APP"))
        assertTrue(rules.contains("Never call get_screen twice in a row on the same screen"))
    }
}
