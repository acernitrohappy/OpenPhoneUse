package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.privacy.CloudModel
import com.phoneuse.privacy.CloudScreenGuard
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GOLOS K24 F3 (K24-3): open_app's screen used to be read before the launched app's window was there (K22: the header
 * said "app: null" after 6 of 7 launches). The executor now reads again until the launched app shows (for a short
 * while), and on a cloud model a screen of no known app is never sent, like the screens of the closed apps (K20).
 */
class LaunchScreenTest {
    private fun node(text: String, y: Int) = UiNode(
        windowId = 0, path = listOf(y), className = "android.widget.TextView", text = text,
        contentDescription = null, hint = null, viewId = null, bounds = Bounds(0, y, 1080, y + 80), clickable = true,
    )

    private val launcher = ScreenSnapshot("com.android.launcher3", 1080, 2400, listOf(node("Контакты", 100)))

    /** Right after the launch: only the status bar and the shade, no app window yet. */
    private val shadeOnly = ScreenSnapshot(null, 1080, 2400, listOf(node("12:30", 0), node("Мама: ключ под ковриком", 100)))
    private val contacts = ScreenSnapshot("com.google.android.contacts", 1080, 2400, listOf(node("Поиск контактов", 100)))

    private fun call(args: String) = InputItem.FunctionCall("l1", "open_app", args)

    /** Before the launch [launcher]; then [late] reads of [between]; then [after]. */
    private fun device(between: ScreenSnapshot, late: Int, after: ScreenSnapshot = contacts) = FakeDeviceController(listOf(launcher)).apply {
        var reads = 0
        snapshotHook = { s ->
            if (calls.none { it.startsWith("launchApp") }) s else if (reads++ < late) between else after
        }
    }

    @Test fun openAppWaitsForTheLaunchedAppsWindow() = runTest {
        val dev = device(shadeOnly, late = 3)
        val r = ToolExecutor(dev, FakeUserGate()).execute(call("""{"package":"com.google.android.contacts","fresh":true}"""), TreeCompressor.compress(launcher))
        assertTrue(r.output, r.output.startsWith("OK"))
        assertEquals("com.google.android.contacts", r.screen!!.packageName)
        assertTrue(r.output, r.output.contains("app: com.google.android.contacts"))
        assertFalse(r.output, r.output.contains("app: null"))
    }

    @Test fun theAppBeforeTheLaunchIsNotTakenForTheLaunchedOne() = runTest {
        val dev = device(launcher, late = 2)
        val r = ToolExecutor(dev, FakeUserGate()).execute(call("""{"package":"com.google.android.contacts"}"""), TreeCompressor.compress(launcher))
        assertEquals("com.google.android.contacts", r.screen!!.packageName)
    }

    @Test fun aLaunchThatNeverShowsEndsAfterABoundedWait() = runTest {
        val dev = device(shadeOnly, late = Int.MAX_VALUE)
        val r = ToolExecutor(dev, FakeUserGate()).execute(call("""{"package":"com.google.android.contacts"}"""), TreeCompressor.compress(launcher))
        assertEquals(null, r.screen!!.packageName)
        val reads = dev.calls.count { it == "snapshot()" }
        assertTrue("$reads reads", reads <= ToolExecutor.LAUNCH_LOOKS + 4)
    }

    @Test fun onACloudModelAScreenOfNoKnownAppIsNeverSent() = runTest {
        val gate = FakeUserGate()
        val guard = CloudScreenGuard(CloudModel("Claude (test)") { true }, gate)
        assertEquals(CloudScreenGuard.UNKNOWN_APP, guard.refusal(null) { "?" })
        // A "yes" for one app does not open the next unknown screen, and the unknown screen asks nothing.
        assertEquals(null, guard.refusal("com.android.chrome") { "Chrome" })
        assertEquals(CloudScreenGuard.UNKNOWN_APP, guard.refusal(null) { "?" })
        assertEquals(1, gate.confirms.size)

        // Through the executor: the launch never showed its window, so the shade text stays on the phone.
        val dev = device(shadeOnly, late = Int.MAX_VALUE)
        val ex = ToolExecutor(dev, FakeUserGate(), screenPrivacy = CloudScreenGuard(CloudModel("Claude (test)") { true }, FakeUserGate()))
        val r = ex.execute(call("""{"package":"com.google.android.contacts"}"""), TreeCompressor.compress(launcher))
        assertFalse(r.output, r.output.contains("ключ под ковриком"))
        assertTrue(r.output, r.output.contains(CloudScreenGuard.UNKNOWN_APP))
        assertTrue(r.screen!!.elements.isEmpty())
    }
}
