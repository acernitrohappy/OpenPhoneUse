package com.phoneuse.ui.home

import android.provider.Settings
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.ui.settings.Permissions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GOLOS K44 (defect D1 of the phone acceptance, ColorOS): the notifications step of the setup checked only showing
 * notifications and said "Done", while Notification access (the listener) was off, so the first "who wrote to me on
 * WhatsApp" failed. Now the step has two statuses and is done only when both are on.
 */
class K44WizardListenerTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun source(path: String): String {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return File(src, "com/phoneuse/$path").readText()
    }

    @Test fun theNotificationsStepIsDoneOnlyWithBothPermissions() {
        val none = SetupFacts()
        assertFalse(FirstRun.done(SetupStep.NOTIFICATIONS, none))
        // D1: showing allowed, reading off: not done.
        assertFalse(FirstRun.done(SetupStep.NOTIFICATIONS, none.copy(notifications = true)))
        assertFalse(FirstRun.done(SetupStep.NOTIFICATIONS, none.copy(notificationReading = true)))
        assertTrue(FirstRun.done(SetupStep.NOTIFICATIONS, none.copy(notifications = true, notificationReading = true)))

        val d1 = FirstRun.notificationsStep(none.copy(notifications = true))
        assertTrue(d1.showing)
        assertFalse(d1.reading)
        assertFalse(d1.done)
    }

    @Test fun theTwoStatusesSayWhatTheyAreAbout() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Готово: показ уведомлений разрешён", FirstRunText.status(true, FirstRun.showingLine(true)))
        assertEquals("Не готово: показ уведомлений выключен", FirstRunText.status(false, FirstRun.showingLine(false)))
        assertEquals("Готово: Lucirion Voice может читать уведомления мессенджеров", FirstRunText.status(true, FirstRun.readingLine(true)))
        assertEquals(
            "Не готово: чтение уведомлений мессенджеров выключено: Lucirion Voice не скажет, кто вам написал",
            FirstRunText.status(false, FirstRun.readingLine(false)),
        )
        // The old wording "уведомления разрешены" no longer claims more than it checks.
        assertFalse(FirstRun.showingLine(true) == "уведомления разрешены")
    }

    @Test fun readingIsNotRequiredForEveryTaskAndTheStepCountStays() {
        val ready = SetupFacts(modelInstalled = true, brainIsPhone = true, accessibility = true, microphone = true)
        assertEquals(emptyList<SetupStep>(), FirstRun.missingForTasks(ready))
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals(8, FirstRun.steps.size)
        assertEquals("Шаг 6 из 8", FirstRun.counter(SetupStep.NOTIFICATIONS))
        assertEquals("Шаг 7 из 8", FirstRun.counter(SetupStep.CHECK))
    }

    @Test fun notificationAccessOpensGolosOwnSwitchFirst() {
        assertEquals(
            listOf(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
            Permissions.notificationAccessActions(30),
        )
        assertEquals(listOf(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), Permissions.notificationAccessActions(29))
        val permissions = source("ui/settings/Permissions.kt")
        assertTrue(permissions.contains("Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME"))
        assertTrue(permissions.contains("ComponentName(context, PhoneUseNotificationListener::class.java).flattenToString()"))
    }

    @Test fun theWizardReadsTheListenerAgainOnReturn() {
        val wizard = source("ui/home/FirstRunScreen.kt")
        assertTrue(wizard.contains("notificationReading = Permissions.status(context, PermissionKey.NOTIFICATION_ACCESS).granted"))
        assertTrue(wizard.contains("Permissions.open(context, PermissionKey.NOTIFICATION_ACCESS)"))
        // The facts are produced again on every resumeTick (MainActivity.onResume).
        assertTrue(wizard.contains("produceState(SetupFacts(), resumeTick"))
        val listener = source("phone/PhoneUseNotificationListener.kt")
        assertTrue(listener.contains("NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)"))
    }
}
