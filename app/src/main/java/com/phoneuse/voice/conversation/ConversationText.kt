package com.phoneuse.voice.conversation

import com.phoneuse.i18n.tr
import com.phoneuse.voice.OpenQuestion

/** GOLOS K66: what the conversation says aloud and shows. Russian comes from tools/i18n/ru.json. */
object ConversationText {
    fun line(line: ConversationLine): String = when (line) {
        ConversationLine.ASK_FINISH_OR_CANCEL -> tr(
            "A task is still running. Finish it first, cancel it for the new one, or add this to it?",
            "작업이 아직 진행 중이에요. 먼저 끝낼까요, 취소하고 새로 할까요, 아니면 지금 작업에 추가할까요?",
        )
        ConversationLine.ASK_AGAIN -> tr("Say: finish, cancel or add.", "끝내기, 취소, 추가 중에서 말해 주세요.")
        ConversationLine.CANCEL_AND_START -> tr("Cancelling it and starting the new one.", "취소하고 새 작업을 시작할게요.")
        ConversationLine.AFTER_THIS -> tr("OK, I'll do it right after this one.", "네, 지금 작업이 끝나면 바로 할게요.")
        ConversationLine.ADDED -> tr("Added to the current task.", "지금 작업에 추가했어요.")
        ConversationLine.STOPPED -> tr("Stopped.", "멈췄어요.")
        ConversationLine.CARRY_ON -> tr("OK, carrying on.", "네, 계속할게요.")
        ConversationLine.INTERRUPTED -> tr("Recording was interrupted. Press the button and say it again.", "녹음이 중단됐어요. 버튼을 누르고 다시 말해 주세요.")
        ConversationLine.NOT_HEARD -> tr("Didn't catch that. Press the button and say it again.", "잘 못 들었어요. 버튼을 누르고 다시 말해 주세요.")
        ConversationLine.WHICH_OPTION -> OpenQuestion.again()
        ConversationLine.QUESTION_WAITS -> OpenQuestion.NOT_AN_ANSWER
        ConversationLine.BYE -> tr("OK. Call me when you need me.", "네. 필요하면 불러 주세요.")
    }

    /** GOLOS K91 (V10): what is said when a conversation ends by itself; null when the user ended it or was told already. */
    fun ended(reason: ConversationEnd): String? = when (reason) {
        ConversationEnd.SILENCE -> tr("I hear nothing, so the conversation is over. Press the mic when you need me.", "말씀이 없어서 대화를 끝낼게요. 필요하면 마이크를 누르세요.")
        ConversationEnd.NO_RUN -> tr("The task did not start. Try again.", "작업이 시작되지 않았어요. 다시 해 보세요.")
        ConversationEnd.STOP_WORD, ConversationEnd.CLOSED, ConversationEnd.CANNOT_LISTEN -> null
    }

    /** GOLOS K91 (V10): the app's window went away, so its microphone may not open. */
    val WINDOW_GONE: String get() = tr("The app's window is closed, so I can't listen. Open the app.", "앱 창이 닫혀 있어서 들을 수 없어요. 앱을 열어 주세요.")

    /** The conversation panel's status line (TalkBack reads it as it changes). */
    fun status(phase: ConversationPhase, listening: Boolean): String = when {
        listening -> tr("Listening…", "듣고 있어요…")
        phase == ConversationPhase.THINKING -> tr("Working on it…", "처리하고 있어요…")
        phase == ConversationPhase.SPEAKING -> tr("Answering…", "답하고 있어요…")
        phase == ConversationPhase.ASKING -> tr("Asking you…", "물어보고 있어요…")
        else -> tr("Conversation", "대화")
    }

    /** The panel's main button: what a press does now (the headset button does the same). */
    fun action(phase: ConversationPhase, listening: Boolean): String = when {
        listening -> tr("Done", "다 말했어요")
        phase == ConversationPhase.THINKING -> tr("Say something", "말하기")
        else -> tr("Interrupt and speak", "끊고 말하기")
    }

    val END: String get() = tr("End conversation", "대화 끝내기")
    val TITLE: String get() = tr("Conversation", "대화")
}
