package com.phoneuse.ui.chat

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** GOLOS K21: the conversation list is titled with the app's name, "ГОЛОС" in Russian, not "OpenPhoneUse". */
class DrawerTitleTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    @Test fun titleIsGolos() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Lucirion Voice", DRAWER_TITLE)
        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("Lucirion Voice", DRAWER_TITLE)
    }

    @Test fun theDrawerShowsTheTitleNotTheOldName() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val drawer = File(src, "com/phoneuse/ui/chat/DrawerContent.kt").readText()
        assertFalse(drawer.contains("Text(\"OpenPhoneUse\""))
        assertTrue(drawer.contains("Text(DRAWER_TITLE"))
    }
}
