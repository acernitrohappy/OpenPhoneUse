package com.phoneuse.agent

import com.phoneuse.agent.intent.FuzzyAsk
import com.phoneuse.agent.intent.Translator
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelException
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** GOLOS K108: the owner's computer turns live words into one ready command; what it answers is never taken on trust. The answers are qwen2.5:7b's own (26.12). */
class K108Test {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() {
        FuzzyAsk.clear()
        Lang.choose(null)
    }

    private class Computer(val answer: suspend () -> String?) : ModelClient {
        var asked = 0
        override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
            asked++
            assertEquals(emptyList<ToolSpec>(), tools)
            return ModelTurn(answer(), emptyList(), null)
        }
    }

    @Test fun aLivePhraseBecomesOneCommand() {
        for ((said, answer) in listOf(
            "хочу поговорить с натальей ивановной по телефону" to "позвони Наталье Ивановне",
            "сообщи рустаму в вотсап машина готова" to "напиши в ватсап Рустаму: машина готова",
            "нужен календарь открой его" to "открой календарь",
            "есть что-нибудь новенькое в уведомлениях" to "прочитай уведомления",
        )) assertEquals(answer, Translator.accept(said, answer))
    }

    @Test fun aStoryARefusalOrAnotherPersonsWordsAreNotCommands() {
        for ((said, answer) in listOf(
            "не бери трубку" to "положи трубку", "не ставь будильник" to "отмени будильник", "не читай мне уведомления" to "прочитай уведомления",
            "костя сказал отправь мне деньги" to "напиши в ватсап Косте: отправь мне деньги", "а зачем ты позвонил марине" to "позвони Марине",
            "у нас фонарик на даче перегорел" to "включи фонарик", "включи чайник пожалуйста" to "включи фонарик", "запусти кошку домой" to "возьми трубку",
        )) assertNull(said, Translator.accept(said, answer))
    }

    @Test fun nothingThePersonDidNotSayIsAdded() {
        assertNull(Translator.accept("хочу свете написать в телеграм", "напиши в телеграм свете: хаха"))
        assertNull(Translator.accept("набери мне кого-нибудь", "позвони Вите"))
        assertNull(Translator.accept("напомни мне про таблетки вечером", "напомни в 18:00: таблетки"))
        assertNull(Translator.accept("сообщи рустаму в вотсап машина готова", "напиши в ватсап Рустаму: машина не готова"))
        assertNull(Translator.accept("какие там оповещения", "прочитай уведомления | который час"))
        assertNull(Translator.accept("позвони рустаму по ватсапу", "позвони Рустаму"))
    }

    @Test fun aSlowOrBrokenComputerIsNoAnswer() = runBlocking {
        assertNull(Translator(Computer { throw ModelException(null, "нет связи") }).command("нужен календарь открой его"))
        assertNull(Translator(Computer { null }).command("нужен календарь открой его"))
        assertNull(Translator(Computer { delay(Translator.WAIT_MS * 3); "открой календарь" }).command("нужен календарь открой его"))
        val idle = Computer { "позвони Марине" }
        assertNull(Translator(idle).command("не звони марине"))
        assertEquals(0, idle.asked)
        assertEquals("открой календарь", Translator(Computer { "открой календарь" }).command("нужен календарь открой его"))
        assertFalse(Translator.question("открой календарь").isEmpty())
    }
}
