package com.phoneuse.risk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K29, audit finding 13: in Facebook Messenger, Instagram Direct, Discord, Slack, VK and MAX a send button is a strong
 * SEND by its view id (a "send" part) or its short label, like in WhatsApp and Telegram, also when the icon has no label.
 */
class MessengerSendIdTest {
    private val apps = listOf("com.facebook.orca", "com.instagram.android", "com.discord", "com.Slack", "com.vkontakte.android", "com.vk.im", "ru.oneme.app")

    @Test fun anUnlabeledSendIconIsAStrongSendByItsId() {
        for (pkg in apps) {
            assertTrue(pkg, RiskGuard.isMessengerPackage(pkg))
            for (id in listOf("$pkg:id/send_button", "$pkg:id/composer_send", "$pkg:id/sendButton", "$pkg:id/btn_send")) {
                assertEquals("$pkg $id", RiskMatch(RiskCategory.SEND, true), RiskGuard.matchControl(null, pkg, id, null, null))
            }
        }
    }

    @Test fun aShortSendLabelIsAStrongSend() {
        for (pkg in apps) {
            for (label in listOf("Send", "Отправить", "Изпрати", "Enviar")) {
                assertEquals("$pkg $label", RiskMatch(RiskCategory.SEND, true), RiskGuard.matchControl(label, pkg, null, label, null))
            }
        }
    }

    @Test fun otherControlsAndBubblesAreNotSends() {
        for (pkg in apps) {
            assertFalse(pkg, RiskGuard.messengerSend(pkg, "$pkg:id/emoji_button", "Emoji", null))
            assertFalse(pkg, RiskGuard.messengerSend(pkg, "$pkg:id/sender_name", null, "Мама Оля"))
            // A message that mentions sending is longer than a button's name.
            assertFalse(pkg, RiskGuard.messengerSend(pkg, null, null, "Отправить тебе фото с дачи, когда вернусь домой?"))
        }
        // An app not in the list keeps the old behaviour (no strict rule).
        assertFalse(RiskGuard.messengerSend("com.example.notes", "com.example.notes:id/send", null, null))
    }
}
