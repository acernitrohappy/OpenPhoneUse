package com.phoneuse.agent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** GOLOS K106: a question sent to a person keeps its «что»; «пожалуйста» after the verb is not a name. */
class K106Test {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)

    @After fun back() = Lang.choose(null)

    private fun text(said: String): String? = (QuickIntent.parse(said) as? QuickIntent.Message)?.text

    @Test fun aQuestionKeepsItsWhat() {
        assertEquals("Что ты молчишь", text("напиши в телеграм Грише что ты молчишь"))
        assertEquals("Что ты ешь на ужин", text("напиши маме, что ты ешь на ужин"))
        assertEquals("Что с тобой", text("напиши маме что с тобой"))
        assertEquals("Что купить в магазине", text("напиши маме что купить в магазине"))
        assertEquals("Что ты делаешь", (QuickIntent.parse("ответь ей, что ты делаешь") as? QuickIntent.ReplyLast)?.text)
    }

    @Test fun aJoiningWhatIsStillLeftOut() {
        assertEquals("Я дома", text("напиши маме, что я дома"))
        assertEquals("Скоро буду", text("напиши маме что скоро буду"))
        assertEquals("Всё хорошо", text("напиши маме: всё хорошо"))
        assertEquals("Всё хорошо", (QuickIntent.parse("ответь ей, что всё хорошо") as? QuickIntent.ReplyLast)?.text)
    }

    @Test fun pleaseIsNotAName() {
        val m = QuickIntent.parse("напиши пожалуйста Марине в ватсап ну ладно тогда до завтра") as QuickIntent.Message
        assertEquals("Марине", m.who)
        assertEquals("whatsapp", m.app)
        assertEquals("Ну ладно тогда до завтра", m.text)
    }
}
