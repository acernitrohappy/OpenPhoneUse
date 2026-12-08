package com.phoneuse.voice.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K66: which short phrases the conversation takes for itself, and which go to the agent. */
class ConversationWordsTest {
    @Test fun `ending phrases in several languages`() {
        for (p in listOf("Хватит", "стоп.", "Спасибо, всё!", "всё", "на сегодня всё", "ну всё, спасибо", "пока", "Thanks, that's all", "stop", "bye", "Gracias", "дякую", "그만")) {
            assertTrue(p, ConversationWords.endsConversation(p))
        }
    }

    @Test fun `a task is never an ending phrase`() {
        for (p in listOf("останови таймер", "напиши «всё в порядке»", "спасибо скажи маме", "хорошо", "да", "", "стоп стоп стоп стоп стоп стоп стоп")) {
            assertFalse(p, ConversationWords.endsConversation(p))
        }
        assertFalse(ConversationWords.endsConversation(null))
    }

    @Test fun `stop phrases during a task`() {
        for (p in listOf("стоп", "Отмена!", "хватит", "останови", "прекрати пожалуйста", "stop", "cancel", "спасибо, всё")) {
            assertTrue(p, ConversationWords.stopsTask(p))
        }
        for (p in listOf("останови таймер", "отмени будильник на семь", "подожди", "открой карты")) {
            assertFalse(p, ConversationWords.stopsTask(p))
        }
    }

    @Test fun `the answers to finish, cancel or add`() {
        assertEquals(NewTaskChoice.CANCEL, ConversationWords.choice("отмени"))
        assertEquals(NewTaskChoice.CANCEL, ConversationWords.choice("отменить и сделать новое"))
        assertEquals(NewTaskChoice.CANCEL, ConversationWords.choice("cancel it"))
        assertEquals(NewTaskChoice.FINISH, ConversationWords.choice("сначала закончи"))
        assertEquals(NewTaskChoice.FINISH, ConversationWords.choice("потом"))
        assertEquals(NewTaskChoice.FINISH, ConversationWords.choice("подожди"))
        assertEquals(NewTaskChoice.FINISH, ConversationWords.choice("finish first"))
        assertEquals(NewTaskChoice.ADD, ConversationWords.choice("добавь"))
        assertEquals(NewTaskChoice.ADD, ConversationWords.choice("add it"))
        assertEquals(NewTaskChoice.NEVERMIND, ConversationWords.choice("не надо"))
        assertEquals(NewTaskChoice.NEVERMIND, ConversationWords.choice("забудь"))
        assertEquals(NewTaskChoice.NEVERMIND, ConversationWords.choice("never mind"))
        assertEquals(NewTaskChoice.STOP, ConversationWords.choice("стоп"))
        assertEquals(NewTaskChoice.STOP, ConversationWords.choice("хватит"))
        assertEquals(NewTaskChoice.UNKNOWN, ConversationWords.choice("эээ"))
        assertEquals(NewTaskChoice.UNKNOWN, ConversationWords.choice(""))
        assertEquals(NewTaskChoice.UNKNOWN, ConversationWords.choice(null))
    }
}
