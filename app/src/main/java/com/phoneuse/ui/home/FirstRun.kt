package com.phoneuse.ui.home

import android.content.Context
import com.phoneuse.i18n.tr
import com.phoneuse.voice.SpeechPolicy

/**
 * GOLOS K36: the steps of the first-run setup, in order. GOLOS K92: first whether the owner sees the screen (the app then
 * speaks), then what every command needs (the service, the voice, the microphone); the neural network is last and optional.
 */
enum class SetupStep { SIGHT, LANGUAGE, ACCESSIBILITY, VOICE, MICROPHONE, NOTIFICATIONS, CHECK, MODEL }

/** What the setup checks on the phone, read again whenever the owner comes back from a system screen. */
data class SetupFacts(
    /** A language model file is in place on the phone. */
    val modelInstalled: Boolean = false,
    /** The brain is the phone (Settings: AuthMode.LOCAL). */
    val brainIsPhone: Boolean = false,
    /** A Russian (or other) voice model listens without the internet (Vosk, T-one). */
    val voiceLocal: Boolean = false,
    val accessibility: Boolean = false,
    /** GOLOS K92: the service is on in the phone's settings but does not answer: it has to be turned off and on again. */
    val accessibilityStuck: Boolean = false,
    /** GOLOS K92: a downloaded voice reads aloud (not the phone's own one). */
    val readsLocally: Boolean = false,
    /** Battery: "Unrestricted" (not optimized), so a long task is not cut off. */
    val battery: Boolean = false,
    /** Showing notifications (POST_NOTIFICATIONS): the result of a task, Stop while it works in another app. */
    val notifications: Boolean = false,
    /**
     * GOLOS K44: "Notification access" (the listener PhoneUseNotificationListener), a separate switch: without it GOLOS
     * cannot read messenger notifications ("who wrote to me on WhatsApp").
     */
    val notificationReading: Boolean = false,
    val microphone: Boolean = false,
    /** What the check step heard, or null before it heard anything. */
    val heard: String? = null,
    /** False until the phone was looked at once: nothing is said about steps before that. */
    val read: Boolean = false,
)

/** The pure part of the setup: which steps are done, what is still missing, the words that depend on the phone. */
object FirstRun {
    val steps: List<SetupStep> = SetupStep.entries

    fun done(step: SetupStep, f: SetupFacts): Boolean = when (step) {
        SetupStep.SIGHT, SetupStep.LANGUAGE -> true
        SetupStep.MODEL -> f.modelInstalled && f.brainIsPhone
        SetupStep.VOICE -> f.voiceLocal
        SetupStep.ACCESSIBILITY -> f.accessibility
        SetupStep.NOTIFICATIONS -> notificationsStep(f).done
        SetupStep.MICROPHONE -> f.microphone
        SetupStep.CHECK -> f.heard?.let(::isCheckPhrase) == true
    }

    /** GOLOS K44: the notifications step is two permissions with two statuses; it is done only when both are on. */
    data class NotificationsStatus(val showing: Boolean, val reading: Boolean) {
        val done: Boolean get() = showing && reading
    }

    fun notificationsStep(f: SetupFacts): NotificationsStatus = NotificationsStatus(showing = f.notifications, reading = f.notificationReading)

    /** The service's status line: on, off, or on and silent (GOLOS K92, UX-03). */
    fun serviceLine(f: SetupFacts): String = when {
        f.accessibilityStuck -> tr("the service is on but does not answer: turn it off and on again", "서비스가 켜져 있지만 응답하지 않아요: 껐다가 다시 켜 주세요")
        f.accessibility -> tr("the service is on", "서비스가 켜져 있어요")
        else -> tr("the service is off", "서비스가 꺼져 있어요")
    }

    fun listeningLine(voiceLocal: Boolean): String =
        if (voiceLocal) tr("Lucirion Voice understands speech on the phone", "Lucirion Voice가 휴대폰에서 말을 알아들어요") else tr("no speech recognition yet", "아직 음성 인식이 없어요")

    fun microphoneLine(allowed: Boolean): String =
        if (allowed) tr("the microphone is allowed", "마이크가 허용됐어요") else tr("the microphone is not allowed", "마이크가 허용되지 않았어요")

    fun modelLine(f: SetupFacts): String = when {
        f.modelInstalled && f.brainIsPhone -> tr("the model is on the phone and Lucirion Voice thinks with it", "모델이 휴대폰에 있고 Lucirion Voice가 그것으로 생각해요")
        f.modelInstalled -> tr("the model is on the phone, but Lucirion Voice thinks elsewhere", "모델은 휴대폰에 있지만 Lucirion Voice가 다른 곳에서 생각해요")
        else -> tr("no model on the phone yet", "아직 휴대폰에 모델이 없어요")
    }

    /** The status line of showing notifications ("Готово: показ уведомлений разрешён"). */
    fun showingLine(showing: Boolean): String =
        if (showing) tr("showing notifications is allowed", "알림 표시가 허용됐어요") else tr("showing notifications is off", "알림 표시가 꺼져 있어요")

    /** The status line of reading messenger notifications; when off, says what will not work. */
    fun readingLine(reading: Boolean): String =
        if (reading) {
            tr("Lucirion Voice can read messenger notifications", "Lucirion Voice가 메신저 알림을 읽을 수 있어요")
        } else {
            tr("reading messenger notifications is off: Lucirion Voice can't tell who wrote to you", "메신저 알림 읽기가 꺼져 있어요: 누가 메시지를 보냈는지 Lucirion Voice가 알려 줄 수 없어요")
        }

    /**
     * The steps a task by voice cannot do without; the check step lists them and goes back to them. Not the neural
     * network (GOLOS K92): simple commands, the check's «Открой настройки» among them, work without it.
     */
    fun missingForTasks(f: SetupFacts): List<SetupStep> =
        listOf(SetupStep.ACCESSIBILITY, SetupStep.MICROPHONE).filterNot { done(it, f) }

    /** The home screen offers the setup again after it was skipped, while a task cannot work yet. */
    fun reminderOnHome(state: SetupState, f: SetupFacts): Boolean = state == SetupState.SKIPPED && missingForTasks(f).isNotEmpty()

    /** "Open settings" in any of the app's languages and the usual ways of saying it ("открой настройки", "настройки открой"). */
    fun isCheckPhrase(text: String): Boolean {
        val t = text.lowercase().replace('ё', 'е')
        val settings = listOf("настройк", "settings", "설정").any { it in t }
        val open = listOf("откр", "зайди", "покажи", "запусти", "open", "show", "열어", "켜").any { it in t }
        return settings && open
    }

    fun title(step: SetupStep): String = when (step) {
        SetupStep.SIGHT -> tr("Can you see the screen?", "화면이 보이세요?")
        SetupStep.LANGUAGE -> tr("Language", "언어")
        SetupStep.MODEL -> tr("Neural network (optional)", "신경망 (선택)")
        SetupStep.VOICE -> tr("Voice", "음성")
        SetupStep.ACCESSIBILITY -> tr("The accessibility service", "접근성 서비스")
        SetupStep.NOTIFICATIONS -> tr("Notifications", "알림")
        SetupStep.MICROPHONE -> tr("Microphone", "마이크")
        SetupStep.CHECK -> tr("Check", "확인")
    }

    /** "Step 3 of 8". */
    fun counter(step: SetupStep): String {
        val n = step.ordinal + 1
        val total = steps.size
        return tr("Step $n of $total", "${total}단계 중 ${n}단계")
    }

    /** Which family of Android a phone has, by its maker: their settings screens differ. */
    enum class Skin { COLOROS, MIUI, ONE_UI, OTHER }

    fun skin(manufacturer: String, brand: String = ""): Skin {
        val m = (manufacturer + " " + brand).lowercase()
        return when {
            listOf("oppo", "realme", "oneplus").any { it in m } -> Skin.COLOROS
            listOf("xiaomi", "redmi", "poco").any { it in m } -> Skin.MIUI
            "samsung" in m -> Skin.ONE_UI
            else -> Skin.OTHER
        }
    }

    /**
     * Android 13+ greys out the accessibility switch of an app installed from a file until "Allow restricted
     * settings" is chosen in the app's info screen; where that menu is depends on the phone.
     */
    fun restrictedHint(skin: Skin): String = when (skin) {
        Skin.COLOROS -> tr(
            "If Lucirion Voice is grey in the list (realme, OPPO, OnePlus): Settings › Apps › App management › Lucirion Voice › ⋮ at the top right › Allow restricted settings. Then turn the service on again.",
            "목록에서 Lucirion Voice가 회색이면(realme, OPPO, OnePlus): 설정 › 앱 › 앱 관리 › Lucirion Voice › 오른쪽 위 ⋮ › 제한된 설정 허용. 그다음 서비스를 다시 켜 주세요.",
        )
        Skin.MIUI -> tr(
            "If Lucirion Voice is grey in the list (Xiaomi, Redmi, POCO): Settings › Apps › Manage apps › Lucirion Voice › ⋮ at the top right › Allow restricted settings. Then turn the service on again.",
            "목록에서 Lucirion Voice가 회색이면(Xiaomi, Redmi, POCO): 설정 › 앱 › 앱 관리 › Lucirion Voice › 오른쪽 위 ⋮ › 제한된 설정 허용. 그다음 서비스를 다시 켜 주세요.",
        )
        Skin.ONE_UI, Skin.OTHER -> tr(
            "If Lucirion Voice is grey in the list: Settings › Apps › Lucirion Voice › ⋮ at the top right › Allow restricted settings. Then turn the service on again.",
            "목록에서 Lucirion Voice가 회색이면: 설정 › 애플리케이션 › Lucirion Voice › 오른쪽 위 ⋮ › 제한된 설정 허용. 그다음 서비스를 다시 켜 주세요.",
        )
    }

    /** Where "Unrestricted" battery use is set on this kind of phone. */
    fun batteryHint(skin: Skin): String = when (skin) {
        Skin.COLOROS -> tr(
            "Battery: in Lucirion Voice's app info › Battery usage, allow background activity (Unrestricted). Otherwise ColorOS stops a long task.",
            "배터리: Lucirion Voice 앱 정보 › 배터리 사용에서 백그라운드 활동 허용(제한 없음). 그렇지 않으면 ColorOS가 긴 작업을 멈춰요.",
        )
        Skin.MIUI -> tr(
            "Battery: in Lucirion Voice's app info › Battery saver, choose No restrictions. Otherwise MIUI stops a long task.",
            "배터리: Lucirion Voice 앱 정보 › 배터리 절약에서 제한 없음을 고르세요. 그렇지 않으면 MIUI가 긴 작업을 멈춰요.",
        )
        Skin.ONE_UI, Skin.OTHER -> tr(
            "Battery: in Lucirion Voice's app info › Battery, choose Unrestricted, so a long task is not cut off.",
            "배터리: Lucirion Voice 앱 정보 › 배터리에서 제한 없음을 고르면 긴 작업이 끊기지 않아요.",
        )
    }

    /** The model step's advice: "Your phone has 8 GB of memory. We suggest Gemma 4 E2B (2.59 GB)…". */
    fun modelAdvice(ramGb: Int, title: String?, size: String?): String {
        if (title == null) return tr("Your phone has $ramGb GB of memory.", "이 휴대폰의 메모리는 $ramGb GB예요.")
        val what = if (size == null) title else "$title ($size)"
        return tr(
            "Your phone has $ramGb GB of memory. We suggest $what: downloaded once, then it works without the internet.",
            "이 휴대폰의 메모리는 $ramGb GB예요. $what 을(를) 추천해요. 한 번 내려받으면 인터넷 없이 작동해요.",
        )
    }

    /**
     * GOLOS K41: the voice step's second suggestion, on phones with enough memory only ([SpeechPolicy.offerAccurate]);
     * null on the others, which get Vosk alone.
     */
    fun accurateSpeechAdvice(ramGb: Int, size: String?): String? {
        if (!SpeechPolicy.offerAccurate(ramGb)) return null
        val what = if (size == null) "GigaAM" else "GigaAM ($size)"
        return tr(
            "Your phone has $ramGb GB of memory, so it can also hear accurately: download $what too. Vosk shows the words as you speak, then GigaAM hears the whole phrase again, with about half the mistakes.",
            "이 휴대폰의 메모리는 $ramGb GB라서 더 정확하게 들을 수도 있어요: $what 도 내려받으세요. 말하는 동안 Vosk가 글자를 보여 주고, 그다음 GigaAM이 문장 전체를 다시 들어 실수가 절반쯤으로 줄어요.",
        )
    }
}

/** Whether the setup was finished, skipped, or not yet answered (shown on start). */
enum class SetupState { PENDING, DONE, SKIPPED }

/**
 * Where the answer is kept: the app's own preferences file, written only when the owner finishes or skips the setup
 * (never on start, so the phone suite's "settings unchanged" check sees no change).
 */
class FirstRunStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    val state: SetupState
        get() = when (prefs.getString(KEY, null)) {
            DONE -> SetupState.DONE
            SKIPPED -> SetupState.SKIPPED
            else -> SetupState.PENDING
        }

    fun finish(completed: Boolean) {
        prefs.edit().putString(KEY, if (completed) DONE else SKIPPED).apply()
    }

    companion object {
        const val FILE = "golos_setup"
        private const val KEY = "state"
        private const val DONE = "done"
        private const val SKIPPED = "skipped"
    }
}
