package com.phoneuse.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** K29, audit finding 21: the exported tile editor opens only for our own quick-actions widget or our pencil. */
class QuickActionsConfigAccessTest {
    private val ours = "com.phoneuse/com.phoneuse.widget.QuickActionsWidgetReceiver"

    @Test fun onlyAWidgetIdOfOurQuickActionsProviderOpensIt() {
        assertTrue(QuickActionsConfigAccess.allowed(42, ours, ours, pencil = false))
        // No id, an id AppWidgetManager does not know, another app's widget, another widget of ours.
        assertFalse(QuickActionsConfigAccess.allowed(QuickActionsConfigAccess.INVALID_ID, ours, ours, pencil = false))
        assertFalse(QuickActionsConfigAccess.allowed(42, null, ours, pencil = false))
        assertFalse(QuickActionsConfigAccess.allowed(42, "com.evil/com.evil.Widget", ours, pencil = false))
        assertFalse(QuickActionsConfigAccess.allowed(42, "com.phoneuse/com.phoneuse.widget.BriefWidgetReceiver", ours, pencil = false))
        // Same class name in another package is not ours either.
        assertFalse(QuickActionsConfigAccess.allowed(42, "com.evil/com.phoneuse.widget.QuickActionsWidgetReceiver", ours, pencil = false))
    }

    @Test fun ourSignedPencilOpensItWithoutAWidgetId() {
        assertTrue(QuickActionsConfigAccess.allowed(QuickActionsConfigAccess.INVALID_ID, null, ours, pencil = true))
    }

    @Test fun theInvalidIdIsAppWidgetManagers() {
        assertEquals(0, QuickActionsConfigAccess.INVALID_ID)
    }

    private fun src(rel: String): String =
        (listOf(File("src/main/java/com/phoneuse/$rel"), File("app/src/main/java/com/phoneuse/$rel")).firstOrNull { it.isFile }
            ?: error("$rel not found")).readText()

    @Test fun theActivityChecksBeforeShowingAnythingAndThePencilSigns() {
        val activity = src("widget/QuickActionsConfigActivity.kt")
        val check = activity.indexOf("QuickActionsConfigAccess.allowed(")
        assertTrue(check > 0)
        assertTrue(activity.indexOf("getAppWidgetInfo(widgetId)") in 0 until check)
        assertTrue(activity.indexOf("finish()", check) < activity.indexOf("setContent", check))
        assertTrue(activity.contains("ComponentName(this, QuickActionsWidgetReceiver::class.java)"))
        val widget = src("widget/QuickActionsWidget.kt")
        assertTrue(widget.contains("LaunchToken.widgetAction(QuickActionsConfigAccess.PENCIL)"))
    }
}
