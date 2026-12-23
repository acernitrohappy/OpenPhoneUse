package com.phoneuse.voice

import com.phoneuse.i18n.tr

/**
 * The first-start offer to download the voice models (GOLOS K20, audit finding 5). "Only local voice" is on from the
 * start, so until a voice model is on the phone the assistant neither listens nor speaks with the system's services,
 * and confirmations are answered with the buttons. Shown once, while that is so.
 */
object VoiceModelsNotice {
    /** Whether to offer the download now: only local voice, no local recognizer yet, and not answered before. */
    fun show(localOnly: Boolean, hasLocalRecognizer: Boolean, shown: Boolean): Boolean = localOnly && !hasLocalRecognizer && !shown

    val TITLE: String get() = tr("Voice stays on this phone", "음성은 이 휴대폰에서만")

    val TEXT: String
        get() = tr(
            "Speech is recognised only on this phone, by a downloaded model. Until a voice is downloaded, answers are read by the phone's own voice, and only if it works without the internet. Download the voice models now to talk to the assistant and answer its questions by voice. Until then, confirm with the buttons.",
            "말은 내려받은 모델로 이 휴대폰에서만 알아들어요. 음성을 내려받기 전에는 인터넷 없이 되는 휴대폰의 음성만 답을 읽어요. 지금 음성 모델을 내려받으면 말로 묻고 확인에 답할 수 있어요. 그 전에는 버튼으로 확인해 주세요.",
        )

    /** The dialog said aloud: short, with where its buttons are. */
    val SPOKEN: String
        get() = tr(
            "To understand your voice the app needs speech recognition, it is not downloaded yet. The window in the middle has two buttons: Download on the right, Later on the left.",
            "말을 알아들으려면 음성 인식이 필요한데 아직 내려받지 않았어요. 가운데 창에 버튼이 두 개 있어요. 오른쪽은 내려받기, 왼쪽은 나중에예요.",
        )

    val DOWNLOAD: String get() = tr("Download voice models", "음성 모델 내려받기")

    val LATER: String get() = tr("Later", "나중에")
}
