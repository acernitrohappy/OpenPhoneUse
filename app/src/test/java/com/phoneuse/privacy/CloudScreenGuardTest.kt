package com.phoneuse.privacy

import com.phoneuse.agent.FakeDeviceController
import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.model.InputItem
import com.phoneuse.risk.RiskCategory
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
 * K20, audit finding 4: on a cloud model the screen of each new app asks first, and the screens of messengers, SMS,
 * phone, contacts, gallery, mail, banks and the notification shade never go. Before K20 every screen went to the
 * cloud without a card, so the model could read a chat or the shade around the MESSAGES and NOTIFICATIONS cards.
 */
class CloudScreenGuardTest {
    private val cloud = CloudModel("Claude (test)") { true }

    private fun chat(pkg: String) = ScreenSnapshot(
        pkg, 1080, 2400,
        listOf(
            UiNode(
                windowId = 0, path = listOf(0), className = "android.widget.TextView", text = "Мама: буду в семь, ключ под ковриком",
                contentDescription = null, hint = null, viewId = null, bounds = Bounds(0, 100, 1080, 200),
            ),
        ),
    )

    private fun call(name: String) = InputItem.FunctionCall("c1", name, "{}")

    @Test fun closedAppsNeverGoAndAreNotAskedAbout() = runTest {
        val gate = FakeUserGate()
        val guard = CloudScreenGuard(cloud, gate)
        for (pkg in listOf(
            "com.whatsapp", "org.telegram.messenger", "com.viber.voip", "com.google.android.apps.messaging", "com.samsung.android.messaging",
            "com.samsung.android.dialer", "com.google.android.dialer", "com.samsung.android.app.contacts", "com.google.android.contacts",
            "com.sec.android.gallery3d", "com.google.android.apps.photos", "com.google.android.gm", "com.android.systemui",
            "com.kbstar.kbbank", "bg.dsk.mobilebank", "com.bancolombia.app", "com.revolut.revolut",
        )) {
            assertEquals(pkg, CloudScreenGuard.CLOSED, guard.refusal(pkg) { pkg })
        }
        assertTrue(gate.confirms.isEmpty())
    }

    @Test fun anotherAppAsksOnceAndTheAnswerHoldsForTheRun() = runTest {
        val gate = FakeUserGate()
        val guard = CloudScreenGuard(cloud, gate)
        assertNull(guard.refusal("com.android.chrome") { "Chrome" })
        assertNull(guard.refusal("com.android.chrome") { "Chrome" })
        assertEquals(listOf(RiskCategory.SEND to CloudScreenGuard.ask("Chrome", "Claude (test)")), gate.confirms)
        gate.confirmResult = false
        assertEquals(CloudScreenGuard.REFUSED, guard.refusal("com.example.shop") { "Shop" })
        assertEquals(CloudScreenGuard.REFUSED, guard.refusal("com.example.shop") { "Shop" })
        assertEquals(2, gate.confirms.size)
        // The assistant's own chat goes without a card; with the cloud switched off nothing goes.
        assertNull(guard.refusal("com.phoneuse") { "OpenPhoneUse" })
        assertEquals(CloudScreenGuard.CLOUD_OFF, CloudScreenGuard(CloudModel("x") { false }, gate).refusal("com.android.chrome") { "Chrome" })
        assertEquals(2, gate.confirms.size)
    }

    @Test fun theExecutorNeverHandsAClosedScreenToTheModel() = runTest {
        val gate = FakeUserGate()
        val ex = ToolExecutor(FakeDeviceController(listOf(chat("com.whatsapp"))), gate, screenPrivacy = CloudScreenGuard(cloud, gate))
        for (tool in listOf("get_screen", "screenshot")) {
            val r = ex.execute(call(tool), null)
            assertFalse(tool, r.output.contains("ключ под ковриком"))
            assertTrue(tool, r.output.contains("PRIVATE APP"))
            assertNull(tool, r.screenshot)
            assertTrue(tool, r.screen!!.elements.isEmpty())
        }
        assertTrue(gate.confirms.isEmpty())
    }

    @Test fun aDeclinedAppsScreenIsNotSentAndTheLocalModelStillSeesIt() = runTest {
        val gate = FakeUserGate().apply { confirmResult = false }
        val ex = ToolExecutor(FakeDeviceController(listOf(chat("com.example.notes"))), gate, screenPrivacy = CloudScreenGuard(cloud, gate))
        val r = ex.execute(call("get_screen"), null)
        assertFalse(r.output.contains("ключ под ковриком"))
        assertTrue(r.output.contains("NOT SENT"))
        assertEquals(RiskCategory.SEND, gate.confirms.single().first)
        // The local model (no screen gate) gets the same screen as before.
        val local = ToolExecutor(FakeDeviceController(listOf(chat("com.whatsapp"))), FakeUserGate()).execute(call("get_screen"), null)
        assertTrue(local.output.contains("ключ под ковриком"))
    }

    @Test fun theSettingsTextNoLongerPromisesCardsForScreens() {
        val text = com.phoneuse.ui.settings.CloudPrivacyText.SUBTITLE
        assertTrue(text, text.contains("화면") || text.contains("screen") || text.contains("экран"))
        assertFalse(text, text.contains("요청과 화면을 제공사 서버로 보내고") || text.contains("your request and the screen to the provider's servers") || text.contains("запрос и экран"))
    }
}
