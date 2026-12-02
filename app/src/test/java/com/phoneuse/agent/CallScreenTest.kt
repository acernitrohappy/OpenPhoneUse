package com.phoneuse.agent

import com.phoneuse.model.InputItem
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.RiskGuard
import com.phoneuse.risk.RiskMatch
import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K20, audit finding 1 (critical): a call placed through the screen (the build has no CALL_PHONE, so the model opens
 * tel: and taps the call button) always asks on a CALL card with the number, and a USSD code is never dialled.
 * Before K20 RiskGuard had no call category: every tap below went through without a card.
 */
class CallScreenTest {
    private fun node(text: String? = null, y: Int, desc: String? = null, id: String? = null, editable: Boolean = false) = UiNode(
        windowId = 0, path = listOf(y), className = if (editable) "android.widget.EditText" else "android.widget.ImageButton",
        text = text, contentDescription = desc, hint = null, viewId = id,
        bounds = Bounds(100, y, 980, y + 120), clickable = !editable, editable = editable,
    )

    private fun screen(pkg: String, vararg nodes: UiNode) = ScreenSnapshot(pkg, 1080, 2400, nodes.toList())

    private fun call(name: String, args: String) = InputItem.FunctionCall("c1", name, args)

    private class Rig(val dev: FakeDeviceController, val gate: FakeUserGate, val ex: ToolExecutor)

    private fun rig(vararg s: ScreenSnapshot, inline: Boolean = false): Rig {
        val dev = FakeDeviceController(s.toList())
        val gate = FakeUserGate().apply { confirmResult = false }
        return Rig(dev, gate, ToolExecutor(dev, gate, inlineRisk = inline))
    }

    private val samsung = screen(
        "com.samsung.android.dialer",
        node("+359 888 123 456", 100, editable = true),
        node(null, 500, id = "com.samsung.android.dialer:id/dialButton"),
    )
    private val google = screen(
        "com.google.android.dialer",
        node("+359888123456", 100, editable = true),
        node(null, 500, desc = "dial", id = "com.google.android.dialer:id/dialpad_floating_action_button"),
    )

    @Test fun samsungAndGoogleDialerCallButtonsAskWithTheNumber() = runTest {
        for (s in listOf(samsung, google)) {
            val r = rig(s)
            assertEquals(s.packageName, "CANCELLED by user", r.ex.execute(call("tap", """{"index":2}"""), TreeCompressor.compress(s)).output)
            val (category, summary) = r.gate.confirms.single()
            assertEquals(s.packageName, RiskCategory.CALL, category)
            assertTrue(summary, summary.contains("+359"))
            assertTrue(r.dev.calls.none { it.startsWith("tap(") })
        }
    }

    @Test fun aCoordinateTapOnTheCallButtonAsksToo() = runTest {
        val r = rig(samsung)
        assertEquals("CANCELLED by user", r.ex.execute(call("tap", """{"x":540,"y":560}"""), TreeCompressor.compress(samsung)).output)
        assertEquals(RiskCategory.CALL, r.gate.confirms.single().first)
        assertTrue(r.dev.calls.none { it.startsWith("tap(") })
    }

    @Test fun theModelCannotDeclareACallHarmless() = runTest {
        val r = rig(google, inline = true)
        assertEquals("CANCELLED by user", r.ex.execute(call("tap", """{"index":2,"risk":"none"}"""), TreeCompressor.compress(google)).output)
        assertEquals(RiskCategory.CALL, r.gate.confirms.single().first)
        // And a weak hit the model calls a call becomes a CALL card.
        assertEquals(RiskCategory.CALL, RiskCombine.combine(RiskMatch(RiskCategory.SEND, false), RiskJudge.Judgment(RiskCategory.CALL, null)))
    }

    @Test fun aTelLinkOpensTheDialerAndItsNumberIsOnTheCard() = runTest {
        val bare = screen("com.samsung.android.dialer", node(null, 500, id = "com.samsung.android.dialer:id/dialButton"))
        val r = rig(bare)
        r.gate.confirmResult = true
        assertTrue(r.ex.execute(call("open_uri", """{"uri":"tel:+359888123456"}"""), null).output.startsWith("OK"))
        assertTrue(r.gate.confirms.isEmpty())
        assertTrue(r.dev.calls.contains("openUri(tel:+359888123456)"))
        r.gate.confirmResult = false
        assertEquals("CANCELLED by user", r.ex.execute(call("tap", """{"index":1}"""), TreeCompressor.compress(bare)).output)
        assertEquals(RiskCategory.CALL, r.gate.confirms.single().first)
        assertTrue(r.gate.confirms.single().second.contains("+359888123456"))
    }

    @Test fun ussdCodesAreNeverOpenedNorDialled() = runTest {
        for (uri in listOf("tel:**21*+359888000000%23", "tel:*21*123#", "tel:%2A%2321%23", "intent:*21*1%23#Intent;scheme=tel;action=android.intent.action.DIAL;end")) {
            val r = rig(samsung)
            val out = r.ex.execute(call("open_uri", """{"uri":"$uri"}"""), null).output
            assertTrue("$uri: $out", out.startsWith("ERROR") && out.contains("USSD"))
            assertTrue(uri, r.dev.calls.none { it.startsWith("openUri") })
            assertTrue(uri, r.gate.confirms.isEmpty())
        }
        // Typed on the dialpad instead: the call button refuses it, with no card and no tap.
        val typed = screen("com.samsung.android.dialer", node("**21*0888000000#", 100, editable = true), node(null, 500, id = "com.samsung.android.dialer:id/dialButton"))
        val r = rig(typed)
        val out = r.ex.execute(call("tap", """{"index":2}"""), TreeCompressor.compress(typed)).output
        assertTrue(out, out.startsWith("ERROR") && out.contains("USSD"))
        assertTrue(r.gate.confirms.isEmpty())
        assertTrue(r.dev.calls.none { it.startsWith("tap(") })
    }

    @Test fun theCallCardShowsTheNumberAndIsNeverAnsweredFromTheShade() {
        val copy = com.phoneuse.ui.chat.confirmCopy(RiskCategory.CALL, "번호: +359888123456\ntap: [2]")
        assertEquals("전화 확인", copy.kicker)
        assertEquals(listOf("번호: +359888123456", "tap: [2]"), copy.details)
        assertTrue(com.phoneuse.voice.ConfirmSpeech.buttonOnly(RiskCategory.CALL, "x"))
        assertTrue(!com.phoneuse.notify.NeedsOk.inlineApprove(RiskCategory.CALL))
    }

    @Test fun callLabelsInTheOwnersLanguagesAreStrongCalls() {
        for (label in listOf(
            "Вызов", "Позвонить", "Позвонить Маме", "Аудиозвонок", "Видеозвонок", "Голосовой вызов",
            "Зателефонувати", "Виклик", "Дзвінок", "Відеодзвінок",
            "Обаждане", "Обади се", "Позвъни", "Видеообаждане",
            "Llamar", "Llamada de voz", "Videollamada", "Marcar",
            "Call", "Call Mom", "Voice call", "Video call", "Dial", "📞", "☎",
        )) {
            assertEquals(label, RiskMatch(RiskCategory.CALL, true), RiskGuard.match(label, "com.app"))
        }
    }

    @Test fun callListsAndSettingsAreNotCalls() {
        for (label in listOf(
            "Call history", "Call log", "Call settings", "Calls", "Журнал вызовов", "Вызовы", "Настройки вызовов",
            "Пропущенный вызов", "Звонки", "Historial de llamadas", "Marcar como leído", "Dial pad", "Телефон", "Phone",
        )) {
            assertNotEquals(label, RiskCategory.CALL, RiskGuard.match(label, "com.app")?.category)
        }
    }

    @Test fun voipCallButtonsByIdOrDescription() {
        val call = RiskMatch(RiskCategory.CALL, true)
        assertEquals(call, RiskGuard.matchControl(null, "com.whatsapp", "com.whatsapp:id/menuitem_voice_call", null, null))
        assertEquals(call, RiskGuard.matchControl("Аудиозвонок", "com.whatsapp", null, "Аудиозвонок", null))
        assertEquals(call, RiskGuard.matchControl("Позвонить", "org.telegram.messenger", null, "Позвонить", null))
        assertEquals(call, RiskGuard.matchControl(null, "com.viber.voip", "com.viber.voip:id/menu_viber_call", null, null))
        assertEquals(call, RiskGuard.matchControl(null, "com.samsung.android.dialer", "com.samsung.android.dialer:id/dialButton", null, null))
        // A log list by id is not a call; nor is a call id outside a dialer or VoIP app.
        assertNull(RiskGuard.matchControl(null, "com.google.android.dialer", "com.google.android.dialer:id/call_log_list", null, null))
        assertNull(RiskGuard.matchControl(null, "com.app", "com.app:id/call_button", null, null))
        // A messenger's send button stays a send.
        assertEquals(RiskMatch(RiskCategory.SEND, true), RiskGuard.matchControl(null, "com.whatsapp", "com.whatsapp:id/send", null, null))
    }
}
