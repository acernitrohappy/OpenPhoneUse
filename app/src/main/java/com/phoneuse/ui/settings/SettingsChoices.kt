package com.phoneuse.ui.settings

import com.phoneuse.i18n.tr
import com.phoneuse.app.AssistAction
import com.phoneuse.app.ControlSpeed
import com.phoneuse.app.FontSize
import com.phoneuse.app.InstructionMode
import com.phoneuse.app.QuietHours
import com.phoneuse.app.ScreenContent
import com.phoneuse.app.UnfoldedLayout
import com.phoneuse.app.VoiceLanguage
import com.phoneuse.voice.EndPause
import com.phoneuse.voice.RecognitionMode

/** The settings that open a choice dialog. */
enum class Choice { RETENTION, JOURNAL, ASSIST, SPEED, SUMMARY, QUIET, FONT, UNFOLDED, VOICE, SCREEN, LANGUAGE, INSTRUCTION, RECOGNITION, END_PAUSE }

val RETENTION_LABELS get() = listOf(30 to tr("30 days", "30일"), 90 to tr("90 days", "90일"), 365 to tr("1 year", "1년"), 0 to tr("Forever", "무기한"))
/** GOLOS K57: how long the message journal keeps a message. */
val JOURNAL_LABELS get() = listOf(7 to tr("7 days", "7일"), 30 to tr("30 days", "30일"), 90 to tr("90 days", "90일"))
val ASSIST_LABELS get() = listOf(AssistAction.SUGGEST to tr("Ideas for this screen", "이 화면으로 할 일"), AssistAction.TYPE to tr("Talk right away", "바로 말하기"))
val SPEED_LABELS get() = listOf(ControlSpeed.FAST to tr("Fast", "빠르게"), ControlSpeed.NORMAL to tr("Normal", "보통"), ControlSpeed.SLOW to tr("Slow", "천천히"))
val FONT_LABELS get() = listOf(FontSize.DEFAULT to tr("Default", "기본"), FontSize.LARGE to tr("Large", "크게"), FontSize.LARGEST to tr("Largest", "아주 크게"))
val UNFOLDED_LABELS get() = listOf(UnfoldedLayout.SIDE_BY_SIDE to tr("Chat + result side by side", "대화 + 결과 나란히"), UnfoldedLayout.CHAT_ONLY to tr("Chat only", "대화만"))
val VOICE_LABELS get() = listOf(VoiceLanguage.KOREAN to "한국어", VoiceLanguage.ENGLISH to "English", VoiceLanguage.SYSTEM to tr("Device language", "기기 언어"))
/** GOLOS K31: Settings "Instruction" (the agent prompt: auto = compact for local models, full for the cloud). */
val INSTRUCTION_LABELS get() = listOf(
    InstructionMode.AUTO to tr("Auto", "자동"),
    InstructionMode.COMPACT to tr("Compact", "간단히"),
    InstructionMode.FULL to tr("Full", "전체"),
)
/** GOLOS K41: Settings → Voice → Recognition (voice/RecognitionMode). */
val RECOGNITION_LABELS get() = listOf(
    RecognitionMode.AUTO to tr("Auto", "자동"),
    RecognitionMode.FAST to tr("Fast (Vosk)", "빠르게 (Vosk)"),
    RecognitionMode.ACCURATE to tr("Accurate (GigaAM)", "정확하게 (GigaAM)"),
)
/** GOLOS K73: Settings → Voice → "Pause at the end of a phrase" (voice/EndPause). */
val END_PAUSE_LABELS get() = listOf(
    EndPause.SHORT to tr("Short (1 s)", "짧게 (1초)"),
    EndPause.NORMAL to tr("Normal (1.8 s)", "보통 (1.8초)"),
    EndPause.LONG to tr("Long (2.8 s)", "길게 (2.8초)"),
)
val SCREEN_LABELS get() = listOf(ScreenContent.ALL to tr("Everything", "전부"), ScreenContent.TEXT_ONLY to tr("Text only", "글자만"))

/** "오늘 요약 받기" times (minutes of the day); -1 = off. */
val SUMMARY_OPTIONS = listOf(-1, 7 * 60, 8 * 60, 12 * 60, 18 * 60, 20 * 60, 21 * 60, 22 * 60)

/** "방해하지 않는 시간" spans; the first is off. */
val QUIET_OPTIONS = listOf(
    QuietHours(on = false),
    QuietHours(true, 22 * 60, 7 * 60),
    QuietHours(true, 23 * 60, 7 * 60),
    QuietHours(true, 23 * 60, 6 * 60),
    QuietHours(true, 0, 8 * 60),
)

fun <T> label(options: List<Pair<T, String>>, value: T): String = options.firstOrNull { it.first == value }?.second.orEmpty()

private fun hhmm(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

fun summaryLabel(minute: Int): String = if (minute < 0) tr("Off", "끄기") else hhmm(minute)

/** "23:00–07:00", or "끄기". */
fun quietLabel(q: QuietHours): String = if (!q.on) tr("Off", "끄기") else "${hhmm(q.startMin)}–${hhmm(q.endMin)}"
