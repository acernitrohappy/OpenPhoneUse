package com.phoneuse.agent

import com.phoneuse.cards.PermissionCard
import com.phoneuse.phone.MessengerNotice
import com.phoneuse.phone.MessengerReply
import com.phoneuse.phone.MessengerSource
import com.phoneuse.phone.NoticeMessage
import com.phoneuse.phone.ReplyOutcome
import com.phoneuse.risk.RiskCategory
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.voice.ConfirmVoice
import com.phoneuse.voice.SpeechLang
import com.phoneuse.voice.VoiceConfirmGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** K38: read_messages and reply_message on a fake shade; a reply goes only after "yes", only to a listed sender. */
class MessengerModuleTest {
    private class Shade(
        var notices: MutableList<MessengerNotice>,
        var access: Boolean = true,
        var connected: Boolean = true,
        var outcome: ReplyOutcome = ReplyOutcome.Sent,
    ) : MessengerSource {
        val sent = mutableListOf<Pair<String, String>>()
        override fun accessEnabled() = access
        override suspend fun active(): List<MessengerNotice>? = if (connected) notices.toList() else null
        override suspend fun reply(key: String, text: String): ReplyOutcome {
            if (outcome == ReplyOutcome.Sent) sent += key to text
            return outcome
        }
    }

    private val ctx = object : ToolContext {
        override val screen: CompressedScreen? = null
        override suspend fun settled(head: String, afterTool: String?, launched: String?): ToolResult = error("no screen here")
    }

    private fun ivan(canReply: Boolean = true) = MessengerNotice(
        "0|com.whatsapp|1|ivan", "com.whatsapp", "Иван Тестов", "Ты во сколько будешь?", 30_000,
        messages = listOf(NoticeMessage("Иван Тестов", "Привет!", 29_000), NoticeMessage("Иван Тестов", "Ты во сколько будешь?", 30_000)),
        canReply = canReply,
    )

    private val petr = MessengerNotice(
        "0|org.telegram.messenger|2|petr", "org.telegram.messenger", "Пётр Тестов", "Перезвони", 20_000,
        messages = listOf(NoticeMessage("Пётр Тестов", "Перезвони", 20_000)), canReply = false,
    )
    private val bank = MessengerNotice(
        "0|com.google.android.apps.messaging|3|bank", "com.google.android.apps.messaging", "Тест Банк",
        "Списание 5000 ₽. Код 123456", 25_000, canReply = true,
    )

    private fun shade() = Shade(mutableListOf(ivan(), petr, bank))

    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { (k, v) -> k to kotlinx.serialization.json.JsonPrimitive(v) })

    private fun module(shade: Shade, gate: UserGate, local: Boolean = true) = MessengerModule(shade, gate, { local })

    private suspend fun MessengerModule.read() = run(MessengerModule.READ, JsonObject(emptyMap()), ctx)
    private suspend fun MessengerModule.reply(id: String, text: String) = run(MessengerModule.REPLY, args("id" to id, "text" to text), ctx)

    @Test fun readsSendersGroupedWithIdsAndNeverTheBank() = runTest {
        val r = module(shade(), FakeUserGate()).read()
        val o = Json.parseToJsonElement(r.output).jsonObject
        val items = o["items"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("m1", "m2"), items.map { it["id"]!!.jsonPrimitive.content })
        assertEquals("Иван Тестов", items[0]["from"]!!.jsonPrimitive.content)
        assertEquals(2, items[0]["count"]!!.jsonPrimitive.content.toInt())
        assertEquals("true", items[0]["can_reply"]!!.jsonPrimitive.content)
        assertEquals("false", items[1]["can_reply"]!!.jsonPrimitive.content)
        assertEquals("1", o["bank_hidden"]!!.jsonPrimitive.content)
        assertTrue(o["speak"]!!.jsonPrimitive.content, "Иван Тестов" in o["speak"]!!.jsonPrimitive.content)
        for (s in listOf("Тест Банк", "Списание", "123456")) assertFalse(s, s in r.output)
    }

    @Test fun cloudModelGetsNoNamesAndNoTexts() = runTest {
        val r = module(shade(), FakeUserGate(), local = false).read()
        for (s in listOf("Иван", "Пётр", "Привет", "Перезвони", "Тест Банк", "Списание")) assertFalse(s, s in r.output)
        assertTrue(r.output, "\"id\":\"m1\"" in r.output && "privacy" in r.output)
    }

    @Test fun replyAsksAsSendFirstAndNoSendsNothing() = runTest {
        val s = shade()
        val gate = FakeUserGate().apply { confirmResult = false }
        val m = module(s, gate)
        m.read()
        val r = m.reply("m1", "Буду в семь")
        assertTrue(r.output, r.output.startsWith("CANCELLED"))
        assertTrue(s.sent.isEmpty())
        val (category, summary) = gate.confirms.single()
        assertEquals(RiskCategory.SEND, category)
        assertEquals(MessengerReply.confirmSummary("Иван Тестов", "WhatsApp", "Буду в семь"), summary)
    }

    @Test fun yesSendsToThatNotificationOnly() = runTest {
        val s = shade()
        val m = module(s, FakeUserGate())
        m.read()
        // A recipient in the arguments is not a parameter and changes nothing.
        val r = m.run(MessengerModule.REPLY, args("id" to "m1", "text" to "Буду в семь", "to" to "+79990000000"), ctx)
        assertTrue(r.output, r.output.startsWith("OK: HANDED TO THE APP «Буду в семь»"))
        assertEquals(listOf("0|com.whatsapp|1|ivan" to "Буду в семь"), s.sent)
        val props = MessengerModule.SPECS.first { it.name == MessengerModule.REPLY }.parameters["properties"]!!.jsonObject
        assertEquals(setOf("id", "text"), props.keys)
    }

    @Test fun noRecipientOutsideTheListedChats() = runTest {
        val s = shade()
        val gate = FakeUserGate()
        val m = module(s, gate)
        // Before read_messages nothing is listed.
        assertTrue(m.reply("m1", "Привет").output.startsWith("ERROR: unknown id"))
        m.read()
        for (id in listOf("m3", "+79990000000", "Иван Тестов", "0|com.whatsapp|1|ivan")) {
            assertTrue(id, m.reply(id, "Привет").output.startsWith("ERROR: unknown id"))
        }
        assertTrue(gate.confirms.isEmpty())
        assertTrue(s.sent.isEmpty())
    }

    @Test fun withoutAReplyActionItSaysSoAndAsksNothing() = runTest {
        val s = shade()
        val gate = FakeUserGate()
        val m = module(s, gate)
        m.read()
        val r = m.reply("m2", "Хорошо")
        assertTrue(r.output, r.output.startsWith("NO_REPLY_ACTION") && "without opening the app" in r.output)
        assertTrue(gate.confirms.isEmpty())
        assertTrue(s.sent.isEmpty())
    }

    @Test fun goneOrFailedIsNeverReportedAsSent() = runTest {
        val s = shade()
        val gate = FakeUserGate()
        val m = module(s, gate)
        m.read()
        // Read on the phone in between: the notification and its action are gone; no card, nothing sent.
        s.notices.removeAt(0)
        val gone = m.reply("m1", "Буду")
        assertTrue(gone.output, gone.output.startsWith("ERROR: NOT SENT"))
        assertTrue(gate.confirms.isEmpty())
        // The app refuses the reply after the "yes".
        s.notices.add(0, ivan())
        s.outcome = ReplyOutcome.Failed("the app withdrew its reply action")
        val failed = m.reply("m1", "Буду")
        assertTrue(failed.output, failed.output.startsWith("ERROR: NOT SENT") && "do not say it was" in failed.output)
        s.outcome = ReplyOutcome.NoReplyAction
        assertTrue(m.reply("m1", "Буду").output.startsWith("NO_REPLY_ACTION"))
        assertTrue(s.sent.isEmpty())
    }

    @Test fun bankChatCannotBeAnsweredEvenWithAnAction() = runTest {
        val s = Shade(mutableListOf(bank))
        val gate = FakeUserGate()
        val m = module(s, gate)
        val r = m.read()
        assertFalse(r.output, "\"id\"" in r.output)
        assertTrue(m.reply("m1", "Да").output.startsWith("ERROR: unknown id"))
        assertTrue(gate.confirms.isEmpty() && s.sent.isEmpty())
    }

    @Test fun accessAndListener() = runTest {
        val noAccess = module(Shade(mutableListOf(ivan()), access = false), FakeUserGate()).read()
        assertNotNull(noAccess.card)
        assertEquals(PermissionCard.SETTINGS_NOTIFICATION_LISTENER, (noAccess.card as PermissionCard).settings)
        val notConnected = module(Shade(mutableListOf(ivan()), connected = false), FakeUserGate()).read()
        assertEquals(MessengerModule.NOT_CONNECTED, notConnected.output)
        val empty = module(Shade(mutableListOf()), FakeUserGate()).read()
        assertTrue(empty.output, "\"chats\":0" in empty.output)
        assertTrue(module(shade(), FakeUserGate()).run(MessengerModule.READ, args("app" to "viber"), ctx).output.startsWith("ERROR"))
    }

    /** The reply's card through the voice: a spoken «да» sends, a spoken «нет» does not. */
    private class Voice(private val heard: String) : ConfirmVoice {
        val said = mutableListOf<String>()
        override suspend fun language() = SpeechLang.RU
        override suspend fun say(text: String, lang: SpeechLang): Boolean {
            said += text
            return true
        }
        override suspend fun listen(lang: SpeechLang): String = heard
        override fun announce(text: String, lang: SpeechLang) {}
    }

    /** A card nobody taps. */
    private class Untapped : UserGate {
        override suspend fun confirm(category: RiskCategory, summary: String): Boolean = CompletableDeferred<Boolean>().await()
        override suspend fun ask(question: String, options: List<String>) = ""
        override suspend fun handToUser(reason: String) {}
    }

    @Test fun spokenYesSendsSpokenNoDoesNot() = runTest {
        for ((heard, sends) in listOf("да" to true, "нет" to false)) {
            val s = shade()
            val voice = Voice(heard)
            val m = module(s, VoiceConfirmGate(Untapped(), voice, enabled = { true }, onStop = {}))
            m.read()
            val r = m.reply("m1", "Буду в семь")
            assertEquals(heard, sends, s.sent.isNotEmpty())
            assertEquals(heard, sends, r.output.startsWith(MessengerModule.HANDED))
            val prompt = voice.said.first()
            assertTrue(prompt, "Иван Тестов" in prompt && "WhatsApp" in prompt && "Буду в семь" in prompt)
        }
    }
}
