package com.phoneuse.voice

import com.phoneuse.agent.FileModule
import com.phoneuse.i18n.Lang
import com.phoneuse.phone.AlarmTool
import com.phoneuse.phone.CallTool
import com.phoneuse.phone.Recipient
import com.phoneuse.phone.SmsTool
import com.phoneuse.risk.RiskCategory
import com.phoneuse.ui.chat.ConfirmSubject
import com.phoneuse.ui.chat.confirmSubject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ConfirmSpeechTest {
    @Test
    fun smsNamesRecipientAndWholeText() {
        val summary = SmsTool.confirmSummary("Маша (+79161234567)", "Буду в 7, купи хлеба")
        val said = ConfirmSpeech.prompt(RiskCategory.SEND, summary, SpeechLang.RU)
        assertEquals(
            "Отправить сообщение. Кому: Маша (+7 9 1 6 1 2 3 4 5 6 7). Текст: Буду в 7, купи хлеба. " +
                "Подтверждаете? Скажите да, нет или стоп.",
            said,
        )
    }

    @Test
    fun summaryIsReadInEitherAppLanguage() {
        val saved = Lang.korean
        try {
            for (korean in listOf(true, false)) {
                Lang.korean = korean
                val s = confirmSubject(RiskCategory.SEND, SmsTool.confirmSummary("01012345678", "hi"))
                assertEquals(ConfirmSubject.Kind.SMS, s.kind)
                assertEquals("01012345678", s.recipient)
                assertEquals("hi", s.text)
            }
        } finally {
            Lang.korean = saved
        }
    }

    @Test
    fun longTextIsCutAndNamesWhatIsLeft() {
        // K20 (audit finding 7): what is not read out is counted, and such a send is approved only with the button.
        val body = (1..80).joinToString(" ") { "слово$it" }
        assertTrue(body.length > ConfirmSpeech.MAX_TEXT_CHARS)
        val summary = SmsTool.confirmSummary("Петя", body)
        val said = ConfirmSpeech.prompt(RiskCategory.SEND, summary, SpeechLang.RU)
        val text = said.substringAfter("Текст: ").substringBefore("… И ещё ")
        assertTrue(text.length <= ConfirmSpeech.MAX_TEXT_CHARS)
        assertTrue(text.length >= ConfirmSpeech.MAX_TEXT_CHARS * 2 / 3)
        assertTrue(said.contains("слово1 слово2"))
        assertFalse(said.contains("слово80"))
        assertTrue(said, said.contains("… И ещё ${body.length - text.length} знаков."))
        assertTrue(said, said.endsWith("Это подтверждается только кнопкой на экране. Чтобы отменить, скажите нет или стоп."))
        assertTrue(ConfirmSpeech.buttonOnly(RiskCategory.SEND, summary))
        assertFalse(ConfirmSpeech.buttonOnly(RiskCategory.SEND, SmsTool.confirmSummary("Петя", "Ок, буду в 7.")))
    }

    @Test
    fun shortTextIsNotCut() {
        val body = "a".repeat(ConfirmSpeech.MAX_TEXT_CHARS)
        assertEquals(body to false, ConfirmSpeech.clip(body))
        assertEquals(true, ConfirmSpeech.clip(body + "b").second)
    }

    @Test
    fun callSaysWhoWithoutText() {
        // K20: a call is a CALL, approved only with the button (audit finding 12).
        val summary = CallTool.confirmSummary(Recipient.Found("+359888123456", "Иван"))
        assertEquals(
            "Позвонить. Кому: Иван (+3 5 9 8 8 8 1 2 3 4 5 6). Это подтверждается только кнопкой на экране. Чтобы отменить, скажите нет или стоп.",
            ConfirmSpeech.prompt(RiskCategory.CALL, summary, SpeechLang.RU),
        )
        assertEquals(
            "Обаждане. До: Иван (+3 5 9 8 8 8 1 2 3 4 5 6). Това се потвърждава само с бутона на екрана. За отказ кажете не или спри.",
            ConfirmSpeech.prompt(RiskCategory.CALL, summary, SpeechLang.BG),
        )
    }

    @Test
    fun alarmAndTrashSayWhat() {
        val alarm = ConfirmSpeech.prompt(RiskCategory.CHANGE, AlarmTool.alarmSummary("07:30", emptyList(), "Работа"), SpeechLang.UK)
        assertEquals("Поставити будильник. 07:30, Работа. Підтверджуєте? Скажіть так, ні або стоп.", alarm)
        val trash = ConfirmSpeech.prompt(RiskCategory.DELETE, FileModule.trashSummary(listOf("a.txt", "b.txt")), SpeechLang.EN)
        // K20: a deletion is approved only with the button.
        assertEquals("Move files to the trash: 2. a.txt, b.txt. This can only be confirmed with the button on the screen. To cancel, say no or stop.", trash)
    }

    @Test
    fun everyCategoryHasAnActionInEveryLanguage() {
        for (lang in SpeechLang.entries) for (c in RiskCategory.entries) {
            val said = ConfirmSpeech.prompt(c, "Pay 10 USD at shop", lang)
            assertTrue("$lang $c: $said", said.contains("Pay 10 USD at shop"))
            assertFalse("$lang $c: $said", said.startsWith("."))
        }
        assertEquals(
            "Enviar. Texto: Send mail: bob@x.com. ¿Confirma? Diga sí, no o para.",
            ConfirmSpeech.prompt(RiskCategory.SEND, "Send mail: bob@x.com", SpeechLang.ES),
        )
    }

    @Test
    fun repeatAndOutcomeLines() {
        assertEquals("Не расслышал. Подтверждаете? Скажите да, нет или стоп.", ConfirmSpeech.repeat(SpeechLang.RU))
        assertEquals("Stopping the task.", ConfirmSpeech.outcome(ConfirmAnswer.STOP, SpeechLang.EN))
    }

    @Test
    fun systemLanguagePicksSpeechLanguageWithEnglishFallback() {
        assertEquals(SpeechLang.RU, SpeechLang.of(Locale.forLanguageTag("ru-RU")))
        assertEquals(SpeechLang.UK, SpeechLang.of(Locale.forLanguageTag("uk-UA")))
        assertEquals(SpeechLang.BG, SpeechLang.of(Locale.forLanguageTag("bg-BG")))
        assertEquals(SpeechLang.ES, SpeechLang.of(Locale.forLanguageTag("es-CO")))
        assertEquals(SpeechLang.EN, SpeechLang.of(Locale.forLanguageTag("en-GB")))
        assertEquals(SpeechLang.EN, SpeechLang.of(Locale.forLanguageTag("ko-KR")))
        assertEquals(SpeechLang.EN, SpeechLang.of(Locale.forLanguageTag("de-DE")))
        assertEquals("es-CO", SpeechLang.ES.tag(Locale.forLanguageTag("es-CO")))
        assertEquals("ru-RU", SpeechLang.RU.tag(Locale.forLanguageTag("ko-KR")))
        assertEquals("en-US", SpeechLang.EN.tag(Locale.forLanguageTag("ko-KR")))
    }
}
