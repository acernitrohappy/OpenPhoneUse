package com.phoneuse.privacy

import com.phoneuse.chat.ChatRepository
import com.phoneuse.chat.HistoryBuilder
import com.phoneuse.chat.InMemoryChatRepository
import com.phoneuse.chat.MessageRole
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K09-2: a conversation started on the local model does not hand its history to a cloud model chosen afterwards (the
 * next message starts a new conversation and says so); from a cloud model to the local one the history stays.
 */
class ModelSwitchTest {
    private val chats = InMemoryChatRepository()

    /** What the local model read and answered: a notification's text, in the history. */
    private val personal = "Банк: списание 12 400 лв, карта *1234"

    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    /** One run as AgentRunner does it: where it goes, the history it gets, its message and reply stored. */
    private suspend fun run(
        asked: Long?, local: Boolean, message: String, reply: String = "ok",
        allowed: Boolean = true, usesHistory: Boolean = true,
    ): Triple<ModelSwitch.Start, List<InputItem>, Long> {
        val start = ModelSwitch.start(chats, asked, cloud = !local && allowed, usesHistory = usesHistory, title = message)
        val id = start.conversationId
        val history = if (usesHistory) HistoryBuilder.build(chats.messages(id).first()) else emptyList()
        chats.addMessage(id, MessageRole.USER, message)
        if (local) ModelSwitch.ranLocal(chats, id)
        chats.addMessage(id, MessageRole.ASSISTANT, reply)
        return Triple(start, history, id)
    }

    private fun List<InputItem>.text(): String = joinToString("\n") { it.toString() }

    @Test fun fromTheLocalModelToACloudOneTheHistoryStaysBehind() = runBlocking {
        val (first, _, local) = run(null, local = true, message = "Что пришло от банка?", reply = personal)
        assertNull(first.left)
        assertTrue(chats.localSeen(local))
        // The owner picks a cloud provider and goes on in the same chat.
        val (moved, history, cloud) = run(local, local = false, message = "А сколько это в евро?")
        assertEquals(local, moved.left)
        assertEquals(ModelSwitch.NEW_CONVERSATION, moved.notice)
        assertNotEquals(local, cloud)
        // Nothing of the earlier conversation goes with the request.
        assertTrue(history.isEmpty())
        assertFalse(history.text().contains("12 400"))
        // The earlier conversation stays as it was, on the phone; the new one has only the new message.
        assertEquals(listOf("Что пришло от банка?", personal), chats.messages(local).first().map { it.text })
        assertEquals(listOf("А сколько это в евро?", "ok"), chats.messages(cloud).first().map { it.text })
        // The new conversation is a cloud one: the next cloud message continues it, with its history.
        assertFalse(chats.localSeen(cloud))
        val (again, history2, same) = run(cloud, local = false, message = "Спасибо")
        assertNull(again.left)
        assertEquals(cloud, same)
        assertTrue(history2.text().contains("А сколько это в евро?"))
        assertFalse(history2.text().contains("12 400"))
    }

    @Test fun fromACloudModelToTheLocalOneTheHistoryStays() = runBlocking {
        val (_, _, id) = run(null, local = false, message = "Напомни, о чём мы говорили")
        assertFalse(chats.localSeen(id))
        val (start, history, same) = run(id, local = true, message = "Продолжим")
        assertNull(start.left)
        assertEquals(id, same)
        assertTrue(history.text().contains("Напомни, о чём мы говорили"))
        // Once the local model ran here, going back to the cloud starts over.
        val (back, history3, other) = run(id, local = false, message = "Ещё вопрос")
        assertEquals(id, back.left)
        assertNotEquals(id, other)
        assertTrue(history3.isEmpty())
    }

    @Test fun onlyARunThatSendsHistoryToACloudModelMoves() = runBlocking {
        val (_, _, id) = run(null, local = true, message = "Мои уведомления", reply = personal)
        // A cloud provider the privacy switch refuses sends nothing: the message stays in its conversation.
        assertNull(run(id, local = false, allowed = false, message = "Ещё").first.left)
        // A routine starts from its own prompt, without the history.
        assertNull(run(id, local = false, usesHistory = false, message = "Рутина").first.left)
        // The local model goes on here.
        assertNull(run(id, local = true, message = "Дальше").first.left)
        // A new chat on a cloud model is simply new.
        val (fresh, history, _) = run(null, local = false, message = "Привет")
        assertNull(fresh.left)
        assertTrue(history.isEmpty())
    }

    @Test fun aFlagThatCannotBeReadCountsAsLocal() = runBlocking {
        val broken = object : ChatRepository by chats {
            override suspend fun localSeen(conversationId: Long): Boolean = throw IllegalStateException("disk")
        }
        val id = chats.createConversation("t")
        val start = ModelSwitch.start(broken, id, cloud = true, usesHistory = true, title = "t")
        assertEquals(id, start.left)
        assertNotEquals(id, start.conversationId)
    }

    @Test fun theReplySaysWhy() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals(
            "Новый разговор: прежний шёл на локальной модели, поэтому его история осталась на телефоне и облачной модели не передана.",
            ModelSwitch.NEW_CONVERSATION,
        )
    }

    @Test fun theRunnerDecidesBeforeReadingTheHistory() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val runner = File(dir, "com/phoneuse/app/AgentRunner.kt").readText()
        val resolved = runner.indexOf("val backend = forced?.backend ?: resolveBackend()") // K42: the hybrid brain's cloud run brings its own
        val refusal = runner.indexOf("PrivacyPolicy.refusal(backend.mode, forced != null || settings.cloudAllowed.first(), routine?.thirdParty == true)") // K42: a yes for one task
        val start = runner.indexOf("ModelSwitch.start(")
        val history = runner.indexOf("HistoryBuilder.build(chats.messages(firstId)")
        val marked = runner.indexOf("if (onPhone) ModelSwitch.ranLocal(chats, id)")
        val firstClient = runner.indexOf("CloudRun.client(backend, options, http") // K55: the first model client (CloudRun wraps it for the cloud wait)
        assertTrue(
            "resolve $resolved, refusal $refusal, start $start, history $history, marked $marked, client $firstClient",
            resolved in 0 until refusal && refusal < start && start < history && history < marked && marked < firstClient,
        )
        // The conversation the run reads is the one ModelSwitch chose, and the reply carries its line.
        assertTrue(runner.contains("val firstId = start.conversationId"))
        assertTrue(runner.contains("cloud = backend != null && refusal == null && !onPhone, usesHistory = source.usesHistory()"))
        // K81: the line comes with the move (K09's NEW_CONVERSATION or K81's PC_STAYS), see K81ComputerHistoryTest.
        assertTrue(runner.contains("if (start.left != null) st.notice = start.notice"))
        assertTrue(runner.contains("notice = e.notice"))
    }
}
