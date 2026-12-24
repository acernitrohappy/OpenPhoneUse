package com.phoneuse.agent

import com.phoneuse.digest.JournalQuick
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** GOLOS K98: the last wrong readings the third blind check found. */
class K98HeardTest {
    @Before fun russian() { Lang.choose(AppLanguage.RUSSIAN) }

    @After fun restore() { Lang.choose(null) }

    @Test fun aReplyToSomeoneIsNotAReminder() {
        for (t in listOf("скажи ей в ответ буду через десять минут", "скажи ему что буду через час", "сообщи им что приеду в семь")) {
            assertFalse(t, QuickIntent.parse(t) is QuickIntent.Remind)
        }
        for (t in listOf("напомни через десять минут выключить чайник", "скажи мне через час выпить таблетку")) {
            assertTrue(t, QuickIntent.parse(t) is QuickIntent.Remind)
        }
    }

    @Test fun readAloudIsNobodysName() {
        val ask = JournalQuick.parse("что там написали прочти вслух")
        assertFalse("${ask?.who}", ask?.kind == JournalQuick.Kind.FROM)
        assertNotNull(JournalQuick.parse("что там написала мама"))
    }
}
