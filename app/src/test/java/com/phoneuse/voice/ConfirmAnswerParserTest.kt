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
        // K89 (S6): only an explicit yes.
        check(YES, "да", "Да.", "ДА!", "подтверждаю", "отправляй", "да, отправляй пожалуйста", "Да, конечно")
        check(YES, "надсилай", "підтверджую", "авжеж")
        check(YES, "да", "потвърждавам", "изпрати", "разбира се")
        check(YES, "sí", "Si", "SÍ, envíalo", "por supuesto", "sí, por favor")
        check(YES, "yes", "Yes!", "yes, send it", "yes please")
        // «Так» is a yes only to a question asked in Ukrainian.
        for (p in listOf("так", "Так, надсилай")) {
            assertEquals(p, YES, ConfirmAnswerParser.parse(p, SpeechLang.UK))
            for (lang in listOf(null, SpeechLang.RU, SpeechLang.BG)) assertEquals(p, UNKNOWN, ConfirmAnswerParser.parse(p, lang))
        }
    }

    @Test
    fun aListeningCutShortNeverConsents() {
        for (p in listOf("да", "да, отправляй", "yes", "погода", null)) assertEquals(null, ConfirmAnswerParser.fromInterrupted(p))
        for (p in listOf("нет", "не надо", "стоп", "no")) assertEquals(p, ConfirmAnswerParser.fromInterrupted(p))
        // The phone's listener uses it both when cut short and when no final result came.
        val source = java.io.File("src/main/java/com/phoneuse/voice/AndroidConfirmVoice.kt").readText()
        assertEquals(2, Regex("""ConfirmAnswerParser\.fromInterrupted\(it\)""").findAll(source).count())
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
        check(YES, "«Да»", "—да—", "Да...", "ОтПрАвЛяЙ")
        assertEquals(listOf("dont", "send", "it"), ConfirmAnswerParser.tokens("Don't  send, IT!"))
    }
}
