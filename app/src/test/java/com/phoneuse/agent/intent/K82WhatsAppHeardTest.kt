package com.phoneuse.agent.intent

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** GOLOS K82: S9 on the owner's phone heard «открой WhatsApp Бизнес» as «откроется отца бизнес». */
class K82WhatsAppHeardTest {
    @Before fun russian() = Lang.choose(AppLanguage.RUSSIAN)
    @After fun device() = Lang.choose(null)

    @Test fun theMisheardBusinessNameBecomesWhatsAppBusiness() {
        assertEquals("открой ватсап бизнес", SpeechNorm.normalize("откроется отца бизнес"))
        assertEquals("открой ватсап бизнес", SpeechNorm.normalize("открой от отца бизнес"))
        assertEquals("ватсап бизнес", SpeechNorm.normalize("отца бизнес"))
    }

    @Test fun aRealFatherStaysAFather() {
        for (p in listOf("позвони отцу", "напиши отцу про бизнес-план", "отцу нужен бизнес совет")) {
            org.junit.Assert.assertFalse(p, SpeechNorm.normalize(p).contains("ватсап"))
        }
    }
}
