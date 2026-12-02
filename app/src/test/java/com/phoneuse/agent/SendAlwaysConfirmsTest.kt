package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K02: a messenger's send icon without text is a strong SEND (K02-2), and a SEND always asks: with the switch
 * off, with user_authorized, for a routine's saved message (K02-3). Other categories keep asking as before.
 */
class SendAlwaysConfirmsTest {
    private fun call(name: String, args: String) = InputItem.FunctionCall("c1", name, args)

    private fun node(
        top: Int,
        text: String? = null,
        desc: String? = null,
        viewId: String? = null,
        className: String = "android.widget.TextView",
        editable: Boolean = false,
        clickable: Boolean = false,
        left: Int = 100,
        right: Int = 900,
    ) = UiNode(
        windowId = 0, path = listOf(top, left), className = className, text = text, contentDescription = desc, hint = null,
        viewId = viewId, bounds = Bounds(left, top, right, top + 120), clickable = clickable, editable = editable,
    )

    /** A chat of [pkg]: the header, a bubble, a filled message field and an icon-only send button. */
    private fun chat(pkg: String, sendId: String?, sendDesc: String? = null) = ScreenSnapshot(
        pkg, 1080, 2400,
        listOf(
            node(100, text = "Мама"),
            node(1200, text = "Ты где?"),
            node(2200, text = "Скоро буду", className = "android.widget.EditText", editable = true, clickable = true, right = 850),
            node(2200, desc = sendDesc, viewId = sendId, className = "android.widget.ImageButton", clickable = true, left = 880, right = 1040),
        ),
        density = 2.75f,
    )

    private fun sendIndex(s: ScreenSnapshot): Int =
        TreeCompressor.compress(s).elements.entries.first { it.value.className == "android.widget.ImageButton" }.key

    // ---- K02-2 ------------------------------------------------------------------------------

    @Test fun unlabeledSendIconInWhatsAppTelegramGmailAsksAsSend() = runTest {
        val screens = listOf(
            chat("com.whatsapp", "com.whatsapp:id/send"),
            chat("com.whatsapp.w4b", "com.whatsapp.w4b:id/send"),
            chat("org.telegram.messenger", null, sendDesc = "Отправить"),
            chat("org.telegram.messenger", null, sendDesc = "Send"),
            chat("com.google.android.gm", "com.google.android.gm:id/send"),
        )
        for (s in screens) {
            val dev = FakeDeviceController(listOf(s))
            val gate = FakeUserGate().apply { confirmResult = false }
            // The AI judge is on and declares nothing (harmless): the structural match is strong, so it still asks.
            val ex = ToolExecutor(dev, gate, inlineRisk = true)
            val r = ex.execute(call("tap", """{"index":${sendIndex(s)}}"""), TreeCompressor.compress(s))
            assertEquals(s.packageName, "CANCELLED by user", r.output)
            assertEquals(s.packageName, RiskCategory.SEND, gate.confirms.single().first)
            assertTrue(s.packageName, dev.calls.none { it.startsWith("tap") || it.startsWith("click") })
        }
    }

    @Test fun aCoordinateTapOnTheSendIconAsksAsSend() = runTest {
        val s = chat("com.whatsapp", "com.whatsapp:id/send")
        val dev = FakeDeviceController(listOf(s))
        val gate = FakeUserGate().apply { confirmResult = false }
        val r = ToolExecutor(dev, gate, inlineRisk = true).execute(call("tap", """{"x":960,"y":2260}"""), TreeCompressor.compress(s))
        assertEquals("CANCELLED by user", r.output)
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)
    }

    // ---- K02-3 ------------------------------------------------------------------------------

    @Test fun sendAsksWithTheSwitchOffAndUserAuthorized() = runTest {
        val s = chat("com.whatsapp", "com.whatsapp:id/send")
        val gate = FakeUserGate().apply { confirmResult = false }
        val ex = ToolExecutor(FakeDeviceController(listOf(s)), gate, confirmSend = false)
        ex.userSaid("Напиши маме \"Скоро буду\"")
        val r = ex.execute(call("tap", """{"index":${sendIndex(s)},"user_authorized":true}"""), TreeCompressor.compress(s))
        assertEquals("CANCELLED by user", r.output)
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)

        // type_text with submit, claimed and with the switch off: the card too.
        val gate2 = FakeUserGate().apply { confirmResult = false }
        val field = TreeCompressor.compress(s).elements.entries.first { it.value.editable }.key
        val typed = ToolExecutor(FakeDeviceController(listOf(s)), gate2, confirmSend = false)
            .execute(call("type_text", """{"index":$field,"text":"Скоро буду","submit":true,"user_authorized":true}"""), TreeCompressor.compress(s))
        assertEquals("CANCELLED by user", typed.output)
        assertEquals(RiskCategory.SEND, gate2.confirms.single().first)
    }

    @Test fun aRoutinesSavedMessageStillAsks() = runTest {
        val s = chat("com.whatsapp", "com.whatsapp:id/send")
        val saved = FixedSend("Мама", "Скоро буду")
        // The live screen is exactly the saved send...
        assertTrue(saved.matches(TreeCompressor.compress(s)))
        val gate = FakeUserGate().apply { confirmResult = false }
        val r = ToolExecutor(FakeDeviceController(listOf(s)), gate, confirmSend = false, fixedSend = saved)
            .execute(call("tap", """{"index":${sendIndex(s)},"user_authorized":true}"""), TreeCompressor.compress(s))
        // ...and the card shows all the same.
        assertEquals("CANCELLED by user", r.output)
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)
    }

    @Test fun theGateAsksForSendWhateverTheSwitchOrClaim() = runTest {
        val inner = FakeUserGate()
        val gate = ConfirmPolicyGate(inner) { false }.forClaim(true)
        assertTrue(gate.confirm(RiskCategory.SEND, "send"))
        assertEquals(RiskCategory.SEND, inner.confirms.single().first)
        // CHANGE is the switch's only scope now.
        inner.confirms.clear()
        assertTrue(gate.confirm(RiskCategory.CHANGE, "alarm"))
        assertTrue(inner.confirms.isEmpty())
        // MONEY, SECURITY and DELETE always ask, as before.
        for (c in listOf(RiskCategory.MONEY, RiskCategory.SECURITY, RiskCategory.DELETE)) gate.confirm(c, "x")
        assertEquals(listOf(RiskCategory.MONEY, RiskCategory.SECURITY, RiskCategory.DELETE), inner.confirms.map { it.first })
        assertEquals(setOf(RiskCategory.CHANGE), ConfirmPolicy.SWITCHABLE)
        assertTrue(ConfirmPolicy.asks(RiskCategory.SEND, confirmSend = false))
    }
}
