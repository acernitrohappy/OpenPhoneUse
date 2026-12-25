package com.phoneuse.ui

import com.phoneuse.chat.StepLog
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.overlay.AgentPhase
import com.phoneuse.overlay.logLineMax
import com.phoneuse.ui.chat.optionsFitOneRow
import com.phoneuse.ui.chat.stackCardButtons
import com.phoneuse.ui.home.HomeText
import com.phoneuse.ui.theme.GolosPalette
import com.phoneuse.ui.theme.GolosSizes
import com.phoneuse.ui.voice.VoiceCaptionText
import com.phoneuse.voice.VoiceError
import com.phoneuse.voice.VoicePhase
import com.phoneuse.voice.VoiceState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** GOLOS K99: what the screen says is what the app does. */
class K99StateTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
    }

    @After fun restore() {
        Lang.choose(null)
    }

    private fun source(path: String): String =
        listOf(File("src/main/java/com/phoneuse/$path"), File("app/src/main/java/com/phoneuse/$path")).first { it.isFile }.readText()

    @Test fun theLineBesideTheMicrophoneFollowsItsPhase() {
        assertEquals("Секунду…", VoiceCaptionText.line(VoiceState(VoicePhase.STARTING)))
        assertEquals("Слушаю…", VoiceCaptionText.line(VoiceState(VoicePhase.LISTENING)))
        // The microphone is closed: it does not listen any more.
        assertEquals("Разбираю, что вы сказали…", VoiceCaptionText.line(VoiceState(VoicePhase.PROCESSING)))
        assertEquals("открой", VoiceCaptionText.line(VoiceState(VoicePhase.PROCESSING, partial = "открой")))
        // A failure is said, on the setup's check step too.
        assertEquals(VoiceError.NO_MATCH.message, VoiceCaptionText.line(VoiceState(VoicePhase.ERROR, error = VoiceError.NO_MATCH)))
        for (path in listOf("ui/voice/VoiceViews.kt", "ui/home/FirstRunScreen.kt")) {
            assertFalse(path, source(path).contains("\"Listening…\""))
            assertTrue(path, source(path).contains("VoiceCaptionText.line("))
        }
    }

    @Test fun thePanelDoesNotSayWorkingUnderAStoredAnswer() {
        // Started, nothing stored yet (the brain is being looked for).
        assertTrue(HomeText.showStatus(runningHere = true, live = false, wasLive = false))
        assertTrue(HomeText.showStatus(runningHere = true, live = true, wasLive = true))
        assertFalse(HomeText.showStatus(runningHere = true, live = false, wasLive = true))
        assertFalse(HomeText.showStatus(runningHere = false, live = false, wasLive = false))
        assertEquals("Жду вашего ответа", HomeText.status(listOf(StepLog("Открываю настройки")), asking = true))
        assertTrue(source("ui/chat/ChatScreen.kt").contains("asking = card != null"))
    }

    @Test fun cardButtonsAreStackedAtALargeFont() {
        assertFalse(stackCardButtons(GolosSizes.fontScale(1f, 1.15f)))
        assertTrue(stackCardButtons(GolosSizes.fontScale(2f, 1f)))
        assertTrue(stackCardButtons(2f)) // the panel over other apps draws with the system's scale
        assertTrue(optionsFitOneRow(listOf("Да", "Нет")))
        assertFalse(optionsFitOneRow(listOf("Да", "Нет"), fontScale = 2f))
    }

    @Test fun nothingOfAConfirmationIsCutOff() {
        val cards = source("ui/chat/CardViews.kt")
        assertFalse(cards.contains("TextOverflow.Ellipsis"))
        assertFalse(cards.contains("maxLines = 1,"))
        assertEquals(3, Regex("scrolls = true\\)").findAll(cards).count())
        assertTrue(source("overlay/OverlayUi.kt").contains("if (card != null) Modifier.verticalScroll("))
    }

    @Test fun theResultOverAnotherAppIsNotOneLine() {
        assertEquals(5, logLineMax(newest = true, phase = AgentPhase.IDLE))
        assertEquals(2, logLineMax(newest = true, phase = AgentPhase.ACTING))
        assertEquals(1, logLineMax(newest = false, phase = AgentPhase.IDLE))
    }

    @Test fun stopIsAnsweredAndNothingOldIsLeftInTheShade() {
        for (path in listOf("overlay/OverlayManager.kt", "notify/NotifyActionReceiver.kt", "widget/WidgetActions.kt")) {
            assertTrue(path, source(path).contains("StopTold.tell("))
        }
        assertTrue(source("app/AgentRunner.kt").contains("guarded(\"progress cleanup\") { Notifier.cancelProgress(context) }"))
    }

    @Test fun theNumberOnTheChosenPlaceIsReadInBothThemes() {
        for (t in listOf(GolosPalette.light, GolosPalette.dark)) {
            assertTrue(GolosPalette.contrast(t.onPrimary, t.accentText) >= GolosPalette.AA_TEXT)
        }
    }

    @Test fun theWordsAreTheUsersOwn() {
        val kept = tr("Still here. Send again when the task finishes", "입력창에 남아 있어요. 작업이 끝나면 다시 보내 주세요")
        assertTrue(kept, kept.startsWith("Текст остался здесь"))
        val trash = tr("Moves them to the app's trash folder (.PhoneUseTrash). You can restore them later.", "앱 휴지통 폴더(.PhoneUseTrash)로 옮겨요. 나중에 되돌릴 수 있어요.")
        assertFalse(trash, trash.contains("PhoneUse"))
    }
}
