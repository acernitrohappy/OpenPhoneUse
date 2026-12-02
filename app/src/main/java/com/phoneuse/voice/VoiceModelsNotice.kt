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
            "Speech is recognised and read only by voice models on this phone, never by the system's voice services. Download the voice models now to talk to the assistant and answer its questions by voice. Until then, confirm with the buttons.",
            "말은 이 휴대폰의 음성 모델만 알아듣고 읽어 줘요. 시스템 음성 서비스는 쓰지 않아요. 지금 음성 모델을 내려받으면 말로 묻고 확인에 답할 수 있어요. 그 전에는 버튼으로 확인해 주세요.",
        )

    val DOWNLOAD: String get() = tr("Download voice models", "음성 모델 내려받기")

    val LATER: String get() = tr("Later", "나중에")
}
