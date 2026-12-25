package com.phoneuse.ui.voice

import com.phoneuse.i18n.tr
import com.phoneuse.voice.VoicePhase
import com.phoneuse.voice.VoiceState

/** K99: the one line beside a microphone: what it really does now, and why it failed. Pure. */
object VoiceCaptionText {
    fun line(state: VoiceState): String = when {
        state.phase == VoicePhase.ERROR -> state.error?.message.orEmpty()
        state.partial.isNotEmpty() -> state.partial
        // GOLOS K73: until the microphone is really open, "one moment", so the first word is not said too early.
        state.phase == VoicePhase.STARTING -> tr("One moment…", "잠시만요…")
        // The microphone is closed already: "Listening…" would ask to go on speaking.
        state.phase == VoicePhase.PROCESSING -> tr("Working out what you said…", "말한 내용을 알아듣는 중…")
        else -> tr("Listening…", "듣고 있어요…")
    }
}
