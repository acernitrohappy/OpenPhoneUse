package com.phoneuse.ui.home

import com.phoneuse.i18n.tr

/** GOLOS K92: the answer to the setup's first question, «Вы видите экран?». */
enum class Sight { SEES, LOW }

/** What the setup says aloud (GOLOS K92, UX-01) and how it understands a spoken answer. Pure. */
object SetupSpeech {
    val SEES: String get() = tr("I see the screen", "화면이 보여요")
    val LOW: String get() = tr("I see badly or not at all", "잘 안 보이거나 전혀 안 보여요")

    /** Spoken by the first screen itself, before anything is set up; the two buttons are the two halves of the screen. */
    fun greeting(canAnswerByVoice: Boolean): String =
        tr("Hello! This is Lucirion Voice, it runs the phone by your voice.", "안녕하세요! 목소리로 휴대폰을 움직이는 Lucirion Voice예요.") + " " +
            tr("Can you see the screen? If you see it, press the upper half of the screen. If you see badly or not at all, press the lower half.", "화면이 보이세요? 보이면 화면 위쪽 절반을, 잘 안 보이거나 전혀 안 보이면 아래쪽 절반을 누르세요.") +
            if (canAnswerByVoice) " " + tr("Or answer by voice after this message.", "아니면 이 안내가 끝난 뒤 말로 답해 주세요.") else ""

    private val LOW_WORDS = listOf("плохо", "слаб", "слеп", "незряч", "не виж", "невиж", "не очень", "badly", "not", "blind", "안 보", "못 봐")
    private val SEES_WORDS = listOf("виж", "see", "보여", "보입")
    private val NO = setOf("нет", "no", "아니요", "아니")
    private val YES = setOf("да", "ага", "yes", "네", "예")

    /** «Вижу» / «плохо вижу» / «нет»; null when it is neither. In doubt the answer that turns the voice on wins. */
    fun answer(text: String): Sight? {
        val t = text.lowercase().replace('ё', 'е').replace('’', '\'').trim()
        val words = t.split(Regex("[\\s,.!?;:]+")).toSet()
        return when {
            LOW_WORDS.any { it in t } || "n't" in t || words.any { it in NO } -> Sight.LOW
            SEES_WORDS.any { it in t } || words.any { it in YES } -> Sight.SEES
            else -> null
        }
    }

    /** One step as it is said on arriving: its number and name, what to do, how it stands, where the next button is. */
    fun step(step: SetupStep, f: SetupFacts): String =
        listOf(FirstRun.counter(step) + ". " + FirstRun.title(step) + ".", whatToDo(step, f), status(step, f)?.let { "$it." }, next(step))
            .filterNotNull().filter { it.isNotBlank() }.joinToString(" ")

    /** The step's status, said again when it changes or on coming back from a system screen; null: nothing to report. */
    fun status(step: SetupStep, f: SetupFacts): String? = when (step) {
        SetupStep.SIGHT, SetupStep.LANGUAGE -> null
        SetupStep.ACCESSIBILITY -> FirstRunText.status(f.accessibility, FirstRun.serviceLine(f))
        SetupStep.VOICE -> FirstRunText.status(f.voiceLocal, FirstRun.listeningLine(f.voiceLocal))
        SetupStep.MICROPHONE -> FirstRunText.status(f.microphone, FirstRun.microphoneLine(f.microphone))
        SetupStep.NOTIFICATIONS -> FirstRunText.status(f.notifications, FirstRun.showingLine(f.notifications)) + ". " +
            FirstRunText.status(f.notificationReading, FirstRun.readingLine(f.notificationReading))
        SetupStep.CHECK -> f.heard?.let { tr("Heard: ", "들은 말: ") + it }
        SetupStep.MODEL -> if (f.modelInstalled) FirstRunText.status(f.brainIsPhone, FirstRun.modelLine(f)) else null
    }

    private fun whatToDo(step: SetupStep, f: SetupFacts): String = when (step) {
        SetupStep.SIGHT -> ""
        SetupStep.LANGUAGE -> tr("The app speaks this language. You can leave it as it is.", "앱은 이 언어로 말해요. 그대로 두어도 돼요.")
        SetupStep.ACCESSIBILITY -> if (f.accessibility) "" else tr("Through this service the app sees the screen and presses for you. Press the large button at the bottom, above Next, find Lucirion Voice in the list and turn it on.", "이 서비스로 앱이 화면을 보고 대신 눌러요. 아래쪽 ‘다음’ 위의 큰 버튼을 누르고 목록에서 Lucirion Voice를 찾아 켜 주세요.")
        SetupStep.VOICE -> if (f.voiceLocal) "" else tr("To understand you, the app needs speech recognition. Press the large button at the bottom, above Next: 24 megabytes will be downloaded over Wi-Fi.", "말을 알아들으려면 음성 인식이 필요해요. 아래쪽 ‘다음’ 위의 큰 버튼을 누르세요. Wi-Fi로 24메가바이트를 내려받아요.")
        SetupStep.MICROPHONE -> if (f.microphone) "" else tr("Press the large button at the bottom, above Next, and allow the microphone.", "아래쪽 ‘다음’ 위의 큰 버튼을 누르고 마이크를 허용해 주세요.")
        SetupStep.NOTIFICATIONS -> if (f.notifications && f.notificationReading) "" else tr("So that the app can tell you the result and who wrote to you. Press the large button at the bottom, above Next, and allow it; then once more for reading messages.", "결과와 누가 메시지를 보냈는지 알려 드리려면 필요해요. 아래쪽 ‘다음’ 위의 큰 버튼을 눌러 허용하고, 메시지 읽기를 위해 한 번 더 누르세요.")
        SetupStep.CHECK -> tr("Press the large button at the bottom, above Next, and say: open settings.", "아래쪽 ‘다음’ 위의 큰 버튼을 누르고 말해 보세요: 설정 열어줘.")
        SetupStep.MODEL -> tr("This step can be skipped. Simple commands already work. For complex ones you can add a neural network, it is large and is downloaded over Wi-Fi.", "이 단계는 건너뛰어도 돼요. 간단한 명령은 이미 돼요. 복잡한 일을 하려면 신경망을 추가할 수 있어요. 용량이 커서 Wi-Fi로 내려받아요.")
    }

    private fun next(step: SetupStep): String = when (step) {
        SetupStep.SIGHT -> ""
        SetupStep.MODEL -> tr("The Finish button is at the bottom right.", "마치기 버튼은 오른쪽 아래에 있어요.")
        else -> tr("The Next button is at the bottom right.", "다음 버튼은 오른쪽 아래에 있어요.")
    }

    /** The end of the setup. */
    val FINISHED: String
        get() = tr("The setup is closed. This is the main screen: the large microphone is near the middle, press it and say what to do.", "설정을 닫았어요. 여기는 첫 화면이에요. 가운데쯤에 있는 큰 마이크를 누르고 할 일을 말해 주세요.")
}

/** GOLOS K92: turning «Без экрана» on while no voice is downloaded: what the owner is told. Pure. */
object NoVoiceYet {
    /** [localVoice]: a downloaded voice reads. [phoneVoice]: the phone has its own voice that works without the internet. */
    fun warning(localVoice: Boolean, phoneVoice: Boolean): String? = when {
        localVoice -> null
        phoneVoice -> tr("No voice is downloaded yet, so for now the phone's own voice reads. You can download a better one: ${VOICE_MB} MB.", "아직 내려받은 음성이 없어서 지금은 휴대폰의 음성이 읽어요. 더 좋은 음성을 내려받을 수 있어요: ${VOICE_MB} MB.")
        else -> tr("There is no voice on this phone that works without the internet: answers will not be heard. Download a voice: ${VOICE_MB} MB.", "이 휴대폰에는 인터넷 없이 쓸 음성이 없어서 답이 들리지 않아요. 음성을 내려받으세요: ${VOICE_MB} MB.")
    }

    private const val VOICE_MB = 129
    val TITLE: String get() = tr("Download a voice?", "음성을 내려받을까요?")
    val DOWNLOAD: String get() = tr("Download a voice", "음성 내려받기")
}
