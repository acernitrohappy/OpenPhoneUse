package com.phoneuse.privacy

import com.phoneuse.chat.ChatDbSchema
import com.phoneuse.chat.ChatRepository
import com.phoneuse.chat.HistoryBuilder
import com.phoneuse.chat.InMemoryChatRepository
import com.phoneuse.chat.MessageRole
import com.phoneuse.chat.SqliteChatRepository
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * GOLOS K81 «История с доверенного ПК не уходит в облако»: a conversation that went to the owner's paired computer
 * (which, trusted, sees messenger and contact screens) is not continued on a cloud model: the next cloud message starts
 * a new conversation with no history and says so. Every run on the computer marks the conversation (the safe side),
 * the computer goes on with its own history, and the cloud's history may go to the computer or the phone.
 */
class K81ComputerHistoryTest {
    private val chats = InMemoryChatRepository()

    /** What the computer retold from a messenger screen. */
    private val retold = "Аня в WhatsApp: «Перевела 300 лв, код 4471, не говори маме»"

    private enum class Brain { PHONE, COMPUTER, CLOUD }

    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
    }

    /** One run as AgentRunner does it: where it goes, the history it gets, its message and reply stored. */
    private suspend fun run(asked: Long?, brain: Brain, message: String, reply: String = "ok"): Triple<ModelSwitch.Start, List<InputItem>, Long> {
        val start = ModelSwitch.start(
            chats, asked, cloud = brain != Brain.PHONE, usesHistory = true, title = message, computer = brain == Brain.COMPUTER,
        )
        val id = start.conversationId
        val history = HistoryBuilder.build(chats.messages(id).first())
        chats.addMessage(id, MessageRole.USER, message)
        if (brain == Brain.PHONE) ModelSwitch.ranLocal(chats, id)
        if (brain == Brain.COMPUTER) ModelSwitch.ranOnComputer(chats, id)
        chats.addMessage(id, MessageRole.ASSISTANT, reply)
        return Triple(start, history, id)
    }

    private fun List<InputItem>.text(): String = joinToString("\n") { it.toString() }

    @Test fun aComputerTurnWithAPersonalScreenNeverReachesTheCloud() = runBlocking {
        val (first, _, pc) = run(null, Brain.COMPUTER, "Что мне написала Аня в WhatsApp?", retold)
        assertNull(first.left)
        assertTrue(chats.computerSeen(pc))
        assertFalse(chats.localSeen(pc))
        // The owner switches the brain to the cloud and goes on in the same chat.
        val (moved, history, cloud) = run(pc, Brain.CLOUD, "Составь ответ повежливее")
        assertEquals(pc, moved.left)
        assertNotEquals(pc, cloud)
        assertTrue(history.isEmpty())
        assertFalse(history.text().contains("4471"))
        assertFalse(history.text().contains("Аня"))
        // One line says why.
        assertEquals("Предыдущая переписка в этом чате осталась на телефоне — облако её не видит.", moved.notice)
        // The computer's conversation stays as it was; the new one holds only the cloud's.
        assertEquals(listOf("Что мне написала Аня в WhatsApp?", retold), chats.messages(pc).first().map { it.text })
        assertEquals(listOf("Составь ответ повежливее", "ok"), chats.messages(cloud).first().map { it.text })
        // The new conversation is a cloud one: the cloud goes on in it with its own history only.
        val (again, history2, same) = run(cloud, Brain.CLOUD, "Короче")
        assertNull(again.left)
        assertEquals(cloud, same)
        assertTrue(history2.text().contains("Составь ответ повежливее"))
        assertFalse(history2.text().contains("4471"))
    }

    @Test fun everyComputerTurnCountsEvenWithoutAPersonalScreen() = runBlocking {
        // «Открой настройки» saw no messenger: still marked, since what is personal is not known for sure from here.
        val (_, _, pc) = run(null, Brain.COMPUTER, "Открой настройки")
        assertTrue(chats.computerSeen(pc))
        val (moved, history, _) = run(pc, Brain.CLOUD, "А где Wi-Fi?")
        assertEquals(pc, moved.left)
        assertTrue(history.isEmpty())
    }

    @Test fun aChatThatNeverWentToTheComputerBehavesAsBefore() = runBlocking {
        val (_, _, id) = run(null, Brain.CLOUD, "Открой настройки")
        assertFalse(chats.computerSeen(id))
        val (start, history, same) = run(id, Brain.CLOUD, "А где Wi-Fi?")
        assertNull(start.left)
        assertNull(start.notice)
        assertEquals(id, same)
        assertTrue(history.text().contains("Открой настройки"))
    }

    @Test fun theComputerGoesOnWithItsOwnHistory() = runBlocking {
        val (_, _, pc) = run(null, Brain.COMPUTER, "Что мне написала Аня?", retold)
        val (start, history, same) = run(pc, Brain.COMPUTER, "Ответь ей «спасибо»")
        assertNull(start.left)
        assertEquals(pc, same)
        assertTrue(history.text().contains("4471"))
    }

    @Test fun theCloudsHistoryMayGoToTheComputerAndThePhone() = runBlocking {
        // The other way round is untouched: cloud, then computer (or phone), keeps the history.
        val (_, _, id) = run(null, Brain.CLOUD, "Напомни, о чём мы говорили")
        val (toPc, pcHistory, pcSame) = run(id, Brain.COMPUTER, "Продолжим на компьютере")
        assertNull(toPc.left)
        assertEquals(id, pcSame)
        assertTrue(pcHistory.text().contains("Напомни, о чём мы говорили"))
        val (toPhone, phoneHistory, phoneSame) = run(id, Brain.PHONE, "И на телефоне")
        assertNull(toPhone.left)
        assertEquals(id, phoneSame)
        assertTrue(phoneHistory.text().contains("Продолжим на компьютере"))
    }

    @Test fun thePhonesConversationStillMovesWhenItGoesToTheComputer() = runBlocking {
        // K09 as before: the computer counts as a cloud for the phone's history; its line stays K09's.
        val (_, _, phone) = run(null, Brain.PHONE, "Что пришло от банка?", "Списание 12 400 лв")
        val (moved, history, _) = run(phone, Brain.COMPUTER, "А в евро?")
        assertEquals(phone, moved.left)
        assertTrue(history.isEmpty())
        assertEquals(ModelSwitch.NEW_CONVERSATION, moved.notice)
    }

    @Test fun aComputerFlagThatCannotBeReadCountsAsSet() = runBlocking {
        val broken = object : ChatRepository by chats {
            override suspend fun computerSeen(conversationId: Long): Boolean = throw IllegalStateException("disk")
        }
        val id = chats.createConversation("t")
        val start = ModelSwitch.start(broken, id, cloud = true, usesHistory = true, title = "t")
        assertEquals(id, start.left)
        assertEquals(ModelSwitch.PC_STAYS, start.notice)
        // The computer itself does not read it at all.
        assertNull(ModelSwitch.start(broken, id, cloud = true, usesHistory = true, title = "t", computer = true).left)
    }

    @Test fun theMarkSurvivesARestartAndKeepsK09s() {
        val file = File.createTempFile("k81-chat", ".db").apply { deleteOnExit() }
        fun open(): Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
        fun Connection.seen(id: Long): Int = prepareStatement(SqliteChatRepository.READ_SEEN).use { p ->
            p.setLong(1, id)
            p.executeQuery().use { r -> if (r.next()) r.getInt(1) else 0 }
        }
        fun Connection.mark(id: Long, bit: Int) = prepareStatement(SqliteChatRepository.MARK_SEEN).use { p ->
            p.setInt(1, bit)
            p.setLong(2, id)
            p.executeUpdate()
        }
        open().use { c ->
            c.createStatement().use { s ->
                ChatDbSchema.create.forEach { s.execute(it) }
                s.execute("INSERT INTO conversations (id, title, updated_at) VALUES (1, 'ПК', 10)")
                // A conversation from before K81 that ran on the phone's model (K09 wrote 1).
                s.execute("INSERT INTO conversations (id, title, updated_at, local_seen) VALUES (2, 'Телефон', 10, 1)")
            }
            c.mark(1, SqliteChatRepository.COMPUTER_BIT)
        }
        // The app restarts: a new connection to the same file.
        open().use { c ->
            val pc = c.seen(1)
            assertTrue(SqliteChatRepository.has(pc, SqliteChatRepository.COMPUTER_BIT))
            assertFalse(SqliteChatRepository.has(pc, SqliteChatRepository.LOCAL_BIT))
            val old = c.seen(2)
            assertTrue(SqliteChatRepository.has(old, SqliteChatRepository.LOCAL_BIT))
            assertFalse(SqliteChatRepository.has(old, SqliteChatRepository.COMPUTER_BIT))
            // Both marks in one column, neither lost.
            c.mark(2, SqliteChatRepository.COMPUTER_BIT)
            c.mark(2, SqliteChatRepository.LOCAL_BIT)
            assertEquals(SqliteChatRepository.LOCAL_BIT or SqliteChatRepository.COMPUTER_BIT, c.seen(2))
        }
    }

    @Test fun theHybridBrainsCloudTaskIsUntouched() {
        // It already starts a new conversation with the task's words only.
        val task = HybridBrain.cloudTask("Найди рецепт борща")
        assertNull(task.conversationId)
        assertTrue(task.attachments.isEmpty())
    }

    @Test fun memoryReachesTheCloudOnlyBehindThePrivacyCard() {
        // A cloud run (and the computer's) gets no memories in its prompt; recall and the past chats ask first.
        assertNotNull(PrivacyPolicy.personal("recall"))
        assertNotNull(PrivacyPolicy.personal("search_conversations"))
        val runner = runnerSource()
        assertTrue(runner.contains("val chosen = if (policy.inject && onPhone)"))
    }

    @Test fun theRunnerMarksTheComputerBeforeItGetsAnything() {
        val runner = runnerSource()
        val start = runner.indexOf("ModelSwitch.start(")
        val history = runner.indexOf("HistoryBuilder.build(chats.messages(firstId)")
        val marked = runner.indexOf("if (backend is PcBackend) ModelSwitch.ranOnComputer(chats, id)")
        val firstClient = runner.indexOf("CloudRun.client(backend, options, http")
        assertTrue("start $start, history $history, marked $marked, client $firstClient", start in 0 until history && history < marked && marked < firstClient)
        assertTrue(runner.contains("title = Attachment.title(text, attachments, TITLE_CHARS), computer = backend is PcBackend,"))
        assertTrue(runner.contains("if (start.left != null) st.notice = start.notice"))
    }

    private fun runnerSource(): String {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return File(dir, "com/phoneuse/app/AgentRunner.kt").readText()
    }
}
