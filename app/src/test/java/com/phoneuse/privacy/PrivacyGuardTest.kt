package com.phoneuse.privacy

import com.phoneuse.agent.FakeDeviceController
import com.phoneuse.agent.FakeUserGate
import com.phoneuse.agent.MessagingAccess
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.ToolRegistry
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.phone.Contact
import com.phoneuse.phone.ContactsSource
import com.phoneuse.phone.NotificationSource
import com.phoneuse.phone.NotificationTool
import com.phoneuse.phone.SmsMessage
import com.phoneuse.phone.SmsSource
import com.phoneuse.phone.SmsTool
import com.phoneuse.phone.StoredNotification
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.ScreenSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * K08-3: notifications_recent (and every other personal-data tool) on a cloud model: refused while the cloud is not
 * allowed, behind a confirmation card when it is, read freely on the on-phone model.
 */
class PrivacyGuardTest {
    private val now = ZonedDateTime.of(2026, 12, 2, 20, 0, 0, 0, ZoneId.of("Europe/Sofia"))

    private class Notifications(private val at: Long) : NotificationSource {
        var reads = 0
        override fun accessEnabled() = true
        override suspend fun recent(hours: Int): List<StoredNotification> {
            reads++
            return listOf(StoredNotification("k1", "com.whatsapp", "WhatsApp", "Иван", "Сколько мешков отгружаем?", at))
        }
        override suspend fun dismiss(keys: List<String>) = Unit
    }

    private class Sms(private val at: Long) : SmsSource {
        var reads = 0
        override fun canRead() = true
        override fun canSend() = true
        override suspend fun query(since: Long, query: String?, limit: Int): List<SmsMessage> {
            reads++
            return listOf(SmsMessage("+359888123456", "Встреча в 10", at, incoming = true))
        }
        override suspend fun send(to: String, body: String) = Unit
    }

    private val contacts = object : ContactsSource {
        override fun hasPermission() = true
        override fun search(name: String, limit: Int) = listOf(Contact("Иван", listOf("+359888123456"), emptyList()))
    }

    private val hourAgo = now.minusHours(1).toInstant().toEpochMilli()
    private val notifications = Notifications(hourAgo)
    private val sms = Sms(hourAgo)
    private val gate = FakeUserGate()
    private var cloudAllowed = true

    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    /** A run as AgentRunner builds it: [cloud] null is the on-phone model. */
    private fun executor(cloud: CloudModel?) = ToolExecutor(
        FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))),
        gate,
        messaging = MessagingAccess(NotificationTool(notifications) { now }, SmsTool(sms, contacts) { now }),
        registry = { d -> PrivacyGuard.apply(ToolRegistry.modules(d), cloud, d.gate) },
    )

    private val claude = CloudModel("Claude (claude-sonnet-4-5)") { cloudAllowed }

    private fun ToolExecutor.call(name: String, args: String = "{}") = runBlocking { execute(InputItem.FunctionCall("c", name, args), null) }

    @Test fun theCloudModelAsksBeforeReadingNotifications() {
        val ex = executor(claude)
        val first = ex.call("notifications_recent")
        assertEquals(listOf(RiskCategory.SEND to PrivacyPolicy.ask(PersonalData.NOTIFICATIONS, "Claude (claude-sonnet-4-5)")), gate.confirms)
        assertTrue(first.output, first.output.contains("Сколько мешков"))
        assertEquals(1, notifications.reads)
        // Once per kind and run: the second read goes without a card.
        ex.call("notifications_recent")
        assertEquals(1, gate.confirms.size)
        assertEquals(2, notifications.reads)
        // Another kind asks again.
        ex.call("sms_search")
        assertEquals(PrivacyPolicy.ask(PersonalData.MESSAGES, "Claude (claude-sonnet-4-5)"), gate.confirms.last().second)
        assertEquals(1, sms.reads)
    }

    @Test fun aNoReadsNothing() {
        gate.confirmResult = false
        val ex = executor(claude)
        val r = ex.call("notifications_recent")
        assertTrue(r.output, r.output.startsWith("ERROR: the user did not allow"))
        assertEquals(0, notifications.reads)
        // Refused for the rest of the run, without asking again.
        ex.call("notifications_recent")
        assertEquals(1, gate.confirms.size)
        assertEquals(0, notifications.reads)
    }

    @Test fun withoutTheCloudAllowedItIsRefusedWithoutACard() {
        cloudAllowed = false
        val ex = executor(claude)
        val r = ex.call("notifications_recent")
        assertTrue(r.output, r.output.startsWith("ERROR: the cloud model is not allowed to read the user's notifications"))
        assertTrue(gate.confirms.isEmpty())
        assertEquals(0, notifications.reads)
        val s = ex.call("sms_search")
        assertTrue(s.output, s.output.startsWith("ERROR:"))
        assertEquals(0, sms.reads)
    }

    @Test fun theOnPhoneModelReadsWithoutACard() {
        cloudAllowed = false
        val ex = executor(null)
        val r = ex.call("notifications_recent")
        assertTrue(r.output, r.output.contains("Сколько мешков"))
        assertTrue(gate.confirms.isEmpty())
        assertEquals(1, notifications.reads)
    }

    @Test fun theGuardChangesNoToolListAndAsksNothingForOtherTools() {
        val plain = ToolExecutor(
            FakeDeviceController(listOf(ScreenSnapshot("com.app", 1080, 2400, emptyList()))),
            gate,
            messaging = MessagingAccess(NotificationTool(notifications) { now }, SmsTool(sms, contacts) { now }),
        )
        val guarded = executor(claude)
        assertEquals(plain.specs, guarded.specs)
        // A tool that reads nothing personal, and one this run does not offer, go to their module without a card.
        guarded.call("update_plan", """{"steps":[{"text":"a","status":"pending"}]}""")
        val missing = guarded.call("calendar_list", """{"from":"2026-12-02","to":"2026-12-03"}""")
        assertTrue(missing.output, missing.output.startsWith("ERROR"))
        assertTrue(gate.confirms.isEmpty())
    }

    @Test fun everyPersonalDataToolIsCovered() {
        for (tool in listOf("notifications_recent", "sms_search", "find_contact", "recent_calls", "calendar_list", "get_location",
            "list_dir", "search_files", "recall", "search_conversations", "gmail_search", "gmail_read", "drive_search", "drive_read_text")) {
            assertTrue(tool, PrivacyPolicy.personal(tool) != null)
        }
        for (tool in listOf("tap", "get_screen", "send_sms", "ask_user", "finish", "remember", "set_alarm", "daily_digest")) {
            assertNull(tool, PrivacyPolicy.personal(tool))
        }
    }

    @Test fun theCardSaysWhatGoesWhere() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Отправить ваши уведомления облачной модели Claude (x)?", PrivacyPolicy.ask(PersonalData.NOTIFICATIONS, "Claude (x)"))
        assertEquals("Отправить сохранённую память помощника о вас облачной модели Claude (x)?", PrivacyPolicy.ask(PersonalData.MEMORY, "Claude (x)"))
    }
}
