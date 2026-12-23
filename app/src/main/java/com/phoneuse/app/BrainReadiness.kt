package com.phoneuse.app

import com.phoneuse.i18n.tr
import com.phoneuse.model.manager.ModelStatus
import com.phoneuse.pc.PcPairing
import com.phoneuse.privacy.PrivacyPolicy

/** GOLOS K39: what the owner can do about a brain that is not ready; the chat's and the home screen's button. */
enum class BrainFix(val code: String) {
    /** Opens the model manager ("Download a model"), also to watch a download that is going on. */
    DOWNLOAD_MODEL("download_model"),

    /** Opens Settings (sign-in, keys, the computer's address, privacy). */
    OPEN_SETTINGS("open_settings");

    /** The button's words. */
    val label: String
        get() = when (this) {
            DOWNLOAD_MODEL -> tr("Download the model", "모델 내려받기")
            OPEN_SETTINGS -> tr("Open Settings", "설정 열기")
        }

    companion object {
        fun of(code: String?): BrainFix? = entries.firstOrNull { it.code == code }
    }
}

/**
 * GOLOS K39: why the chosen brain cannot take a task now, one reason each, with its own words and its own fix. The
 * old single line "Sign in or add an API key in Settings" was shown for all of them, also when the phone's model, which
 * needs no key, was simply not downloaded yet.
 */
sealed class BrainProblem(val fix: BrainFix) {
    abstract val text: String

    /**
     * GOLOS K92 (UX-05): the home screen's words. Without a neural network the simple commands work all the same
     * ([quickWorks]: Settings "Quick commands without the neural network"), so the banner does not say otherwise.
     */
    open fun banner(quickWorks: Boolean): String = if (quickWorks) SIMPLE_WORK else text

    /** Whether the quick commands run in spite of this problem ([CloudOff] refuses every task before its first step). */
    open val simpleWork: Boolean get() = true

    /** The button under the message. */
    open val button: String get() = fix.label

    /** "On the phone" is chosen and no model file is in place. */
    data object PhoneModelMissing : BrainProblem(BrainFix.DOWNLOAD_MODEL) {
        override val text: String
            get() = tr(
                "The phone's model is not downloaded yet. Open Settings → Download a model (over Wi-Fi)",
                "휴대폰 모델을 아직 내려받지 않았어요. 설정 → 모델 다운로드를 여세요 (Wi-Fi로)",
            )
    }

    /** "On the phone" is chosen and its model is on the way: [percent] of it, at [stage]. */
    data class PhoneModelDownloading(val percent: Int, val stage: Stage) : BrainProblem(BrainFix.DOWNLOAD_MODEL) {
        enum class Stage { DOWNLOADING, WAITING_WIFI, WAITING_NETWORK, CHECKING }

        override val button: String get() = tr("Show the download", "다운로드 보기")

        override fun banner(quickWorks: Boolean): String = if (quickWorks) "$SIMPLE_NOW $text" else text

        override val text: String
            get() = when (stage) {
                Stage.DOWNLOADING -> tr("The model is downloading: $percent%. Wait until it finishes", "모델을 내려받는 중이에요: $percent%. 끝날 때까지 기다려 주세요")
                Stage.WAITING_WIFI -> tr(
                    "The model download is waiting for Wi-Fi: $percent% downloaded. Connect to Wi-Fi and wait until it finishes",
                    "모델 다운로드가 Wi-Fi를 기다려요: $percent% 받음. Wi-Fi에 연결하고 끝날 때까지 기다려 주세요",
                )
                Stage.WAITING_NETWORK -> tr(
                    "The model download is waiting for the network: $percent% downloaded. Wait until it finishes",
                    "모델 다운로드가 네트워크를 기다려요: $percent% 받음. 끝날 때까지 기다려 주세요",
                )
                Stage.CHECKING -> tr("The model is downloaded and being checked: $percent%. Wait until it finishes", "모델을 받았고 확인하는 중이에요: $percent%. 끝날 때까지 기다려 주세요")
            }
    }

    /** GOLOS PC is paired and on, it does not answer, and the phone has no model to fall back on. */
    data object PcUnavailable : BrainProblem(BrainFix.DOWNLOAD_MODEL) {
        override val text: String
            get() = tr(
                "Lucirion Voice PC on the computer does not answer, and the phone has no model yet. Turn on Lucirion Voice PC (same Wi-Fi) or download the model: Settings → Download a model (over Wi-Fi)",
                "컴퓨터의 Lucirion Voice PC가 응답하지 않고 휴대폰에는 아직 모델이 없어요. Lucirion Voice PC를 켜거나 (같은 Wi-Fi) 모델을 내려받으세요: 설정 → 모델 다운로드 (Wi-Fi로)",
            )
    }

    /** "My computer" (an OpenAI-compatible server) is chosen without its address or model. */
    data object ComputerNotSetUp : BrainProblem(BrainFix.OPEN_SETTINGS) {
        override val text: String
            get() = tr(
                "The computer's model is not set up. Open Settings → Brain → My computer",
                "컴퓨터 모델이 설정되지 않았어요. 설정 → 두뇌 → 내 컴퓨터를 여세요",
            )
    }

    /** A cloud provider is chosen without sign-in or key (the old message, unchanged). */
    data object CloudSignIn : BrainProblem(BrainFix.OPEN_SETTINGS) {
        override val text: String
            get() = tr("Sign in or add an API key in Settings", "설정에서 로그인하거나 API 키를 넣어 주세요")
    }

    /** A cloud provider is chosen while "Allow the cloud model" is off (home screen only; a task says the same, K08). */
    data object CloudOff : BrainProblem(BrainFix.OPEN_SETTINGS) {
        override val text: String get() = PrivacyPolicy.CLOUD_OFF
        override val simpleWork: Boolean get() = false
        override fun banner(quickWorks: Boolean): String = text
    }

    companion object {
        val SIMPLE_NOW: String get() = tr("Simple commands already work.", "간단한 명령은 이미 돼요.")
        val SIMPLE_WORK: String get() = SIMPLE_NOW + " " + tr("For complex ones you can add a neural network.", "복잡한 일은 신경망을 추가하면 할 수 있어요.")
    }
}

object BrainReadiness {
    /**
     * What decides readiness. [configured]: the settings' own provider has what it needs (a model file, a sign-in, a
     * key, an address; AgentRunner.resolveBackend != null). [download]: the phone model's download, if one is queued or
     * running. [pcChosen]: GOLOS PC is paired and on ([pcChosen] of the pairing). [pcReachable]: it answered (true), did
     * not (false), or was not asked (null: counted as able to help, so the home screen does not nag on a guess).
     * [cloudAllowed]: Settings "Allow the cloud model", which GOLOS PC needs as well (K37). [phoneModel]: a model file is on
     * the phone, whatever brain is chosen: it takes GOLOS PC's tasks while the computer is off (K80, K92).
     */
    data class Facts(
        val mode: AuthMode,
        val configured: Boolean,
        val download: ModelStatus? = null,
        val pcChosen: Boolean = false,
        val pcReachable: Boolean? = null,
        val cloudAllowed: Boolean = false,
        val phoneModel: Boolean = false,
    )

    /** GOLOS PC would be tried for a task: paired, on, complete (the same test as PcBrain.choose). */
    fun pcChosen(pairing: PcPairing?): Boolean =
        pairing != null && pairing.enabled && pairing.pin.isNotEmpty() && pairing.model.isNotEmpty()

    /** Why a task cannot start now, or null when it can (also when GOLOS PC takes it). */
    fun problem(f: Facts): BrainProblem? {
        if (f.pcChosen && f.cloudAllowed && (f.pcReachable != false || f.phoneModel)) return null
        if (f.configured) return if (PrivacyPolicy.refusal(f.mode, f.cloudAllowed) != null) BrainProblem.CloudOff else null
        return whyNot(f)
    }

    /** The reason for a provider that has nothing configured (AgentRunner: resolveBackend and GOLOS PC gave nothing). */
    fun whyNot(f: Facts): BrainProblem = when (f.mode) {
        AuthMode.LOCAL -> downloading(f.download)
            ?: if (f.pcChosen && f.cloudAllowed && f.pcReachable == false) BrainProblem.PcUnavailable else BrainProblem.PhoneModelMissing
        AuthMode.COMPATIBLE -> BrainProblem.ComputerNotSetUp
        AuthMode.CHATGPT, AuthMode.API_KEY, AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI -> BrainProblem.CloudSignIn
    }

    /** A download on the way, as a reason; null when none is queued or running. */
    fun downloading(status: ModelStatus?): BrainProblem.PhoneModelDownloading? = when (status) {
        is ModelStatus.Downloading -> BrainProblem.PhoneModelDownloading(status.percent, BrainProblem.PhoneModelDownloading.Stage.DOWNLOADING)
        is ModelStatus.Verifying -> BrainProblem.PhoneModelDownloading(status.percent, BrainProblem.PhoneModelDownloading.Stage.CHECKING)
        is ModelStatus.Waiting -> BrainProblem.PhoneModelDownloading(
            status.percent,
            if (status.wifiOnly) BrainProblem.PhoneModelDownloading.Stage.WAITING_WIFI else BrainProblem.PhoneModelDownloading.Stage.WAITING_NETWORK,
        )
        else -> null
    }

    /** Drops GOLOS PC's "working on the phone's model" line when the phone has no model either (it would be wrong). */
    fun withoutPcFallback(notice: String?, pcLine: String): String? =
        notice?.lines()?.filter { it != pcLine }?.joinToString("\n")?.ifEmpty { null }
}
