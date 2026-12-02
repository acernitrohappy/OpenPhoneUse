package com.phoneuse.voice

import com.phoneuse.voice.ConfirmAnswer.NO
import com.phoneuse.voice.ConfirmAnswer.STOP
import com.phoneuse.voice.ConfirmAnswer.UNKNOWN
import com.phoneuse.voice.ConfirmAnswer.YES
import org.junit.Assert.assertEquals
import org.junit.Test

class ConfirmAnswerParserTest {
    private fun check(expected: ConfirmAnswer, vararg phrases: String) {
        for (p in phrases) assertEquals("\"$p\"", expected, ConfirmAnswerParser.parse(p))
    }

    @Test
    fun yesInFiveLanguages() {
        check(YES, "да", "Да.", "ДА!", "ага", "подтверждаю", "отправляй", "так", "так точно", "давай", "да, отправляй пожалуйста", "Да, конечно")
        check(YES, "так", "Так, надсилай", "підтверджую", "авжеж")
        check(YES, "да", "потвърждавам", "добре, изпрати", "разбира се")
        check(YES, "sí", "Si", "SÍ, envíalo", "claro", "vale", "dale", "sí, por favor")
        check(YES, "yes", "Yes!", "yeah", "OK", "okay, send it", "yes please", "go ahead")
    }

    @Test
    fun noInFiveLanguages() {
        check(NO, "нет", "Нет.", "не надо", "не", "нет, не отправляй", "нет не отправляй", "не да", "да нет", "Да, но нет")
        check(NO, "ні", "Ні, не треба", "ні не треба", "не треба")
        check(NO, "не", "Не, недей", "не искам")
        check(NO, "no", "No, gracias", "no lo envíes")
        check(NO, "no", "No!", "nope", "don't", "Don’t send it", "do not send", "yes no")
    }

    @Test
    fun negationWinsOverYes() {
        check(NO, "да не", "не отправляй", "yes, don't", "sí, no", "так, ні", "не давай")
    }

    @Test
    fun stopInFiveLanguages() {
        check(STOP, "стоп", "Стоп!", "отмена", "отмени", "хватит", "стій", "спри", "stop", "Cancel", "para", "detente")
        check(STOP, "нет, стоп", "да, стоп", "no, cancel", "скасуй", "отказ")
    }

    @Test
    fun noiseSilenceAndErrorsAreUnknown() {
        check(UNKNOWN, "", "   ", "...", "?!", "эээ", "погода в Москве", "так себе", "да, но Маше", "hello", "what", "мм", "123")
        assertEquals(UNKNOWN, ConfirmAnswerParser.parse(null))
    }

    @Test
    fun longPhrasesAreNotAPlainYes() {
        check(UNKNOWN, "да да да да да да да да да")
    }

    @Test
    fun punctuationAndCaseAreIgnored() {
        check(YES, "«Да»", "—да—", "Да...", "ДаВаЙ")
        assertEquals(listOf("dont", "send", "it"), ConfirmAnswerParser.tokens("Don't  send, IT!"))
    }
}
