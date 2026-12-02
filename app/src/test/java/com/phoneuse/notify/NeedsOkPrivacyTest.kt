package com.phoneuse.notify

import com.phoneuse.app.ChatCard
import com.phoneuse.risk.RiskCategory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * K20, audit finding 18: the "Needs your OK" notification is private, and the lock screen shows only its public
 * version, with no recipient, text or amount. Before K20 it had no visibility and no public version, so a lock screen
 * set to show content showed whom and what.
 */
class NeedsOkPrivacyTest {
    @Test fun thePublicVersionSaysNothingOfTheCard() {
        val card = ChatCard.Confirm(RiskCategory.SEND, "Маме: код 4512, ключ под ковриком", 3)
        val shown = NeedsOk.publicTitle(card) + " " + NeedsOk.PUBLIC_TEXT
        assertFalse(shown, shown.contains("Маме") || shown.contains("ковриком") || shown.contains("4512"))
    }

    @Test fun theNotificationIsPrivateWithAPublicVersion() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val notifier = File(src, "com/phoneuse/notify/Notifier.kt").readText()
        val needsOk = notifier.substring(notifier.indexOf("fun needsOk("), notifier.indexOf("fun cancelNeedsOk("))
        assertTrue(needsOk.contains(".setVisibility(Notification.VISIBILITY_PRIVATE)"))
        assertTrue(needsOk.contains(".setPublicVersion("))
        assertTrue(needsOk.contains("NeedsOk.PUBLIC_TEXT"))
    }
}
