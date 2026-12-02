package com.phoneuse.agent

import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K09 (from OTCHET-K02): the check "a coordinate tap lands on a messenger's send button" lives in [PointRisk] now,
 * with the same behaviour it had in ToolExecutor (SendAlwaysConfirmsTest.aCoordinateTapOnTheSendIconAsksAsSend
 * still covers it through the executor).
 */
class PointRiskMessengerTest {
    private fun node(top: Int, left: Int, right: Int, viewId: String? = null, desc: String? = null, text: String? = null) = UiNode(
        windowId = 0, path = listOf(top, left), className = "android.widget.ImageButton", text = text, contentDescription = desc,
        hint = null, viewId = viewId, bounds = Bounds(left, top, right, top + 120), clickable = true,
    )

    private fun screen(pkg: String, vararg nodes: UiNode) = TreeCompressor.compress(ScreenSnapshot(pkg, 1080, 2400, nodes.toList(), density = 2.75f))

    @Test fun aTouchOnTheSendButtonOfAMessengerIsASend() {
        val wa = screen("com.whatsapp", node(2200, 880, 1040, viewId = "com.whatsapp:id/send"))
        assertTrue(PointRisk.messengerSendAt(wa, 960, 2260))
        // Just outside the button (right and bottom edges are exclusive).
        assertFalse(PointRisk.messengerSendAt(wa, 1040, 2260))
        assertFalse(PointRisk.messengerSendAt(wa, 960, 2320))
        assertFalse(PointRisk.messengerSendAt(wa, 500, 2260))
        // By its description, in any language.
        val tg = screen("org.telegram.messenger", node(2200, 880, 1040, desc = "Отправить"))
        assertTrue(PointRisk.messengerSendAt(tg, 900, 2210))
    }

    @Test fun notInOtherAppsAndNotOnOtherButtons() {
        // The same view id outside a messenger or mail app is not this rule's.
        assertFalse(PointRisk.messengerSendAt(screen("com.example.notes", node(2200, 880, 1040, viewId = "com.example.notes:id/send")), 960, 2260))
        // Another button of the messenger.
        assertFalse(PointRisk.messengerSendAt(screen("com.whatsapp", node(2200, 880, 1040, viewId = "com.whatsapp:id/camera")), 960, 2260))
    }

    @Test fun theExecutorUsesPointRisksCheck() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val executor = File(dir, "com/phoneuse/agent/ToolExecutor.kt").readText()
        assertTrue(executor.contains("PointRisk.messengerSendAt(screen, point.first, point.second)"))
        assertFalse(executor.contains("private fun messengerSendAt"))
    }
}
