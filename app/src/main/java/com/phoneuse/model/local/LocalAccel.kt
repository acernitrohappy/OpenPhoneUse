package com.phoneuse.model.local

import com.phoneuse.crash.EngineVerdict
import com.phoneuse.i18n.tr

/** GOLOS K51/K52, Settings › Local model › «Ускоритель»: where the phone's model runs. */
enum class Accelerator {
    /**
     * The GPU with the vision part; when the vision part does not load, or after a native crash on the GPU, the GPU
     * without it (K52). Never the CPU by itself: the CPU is only the owner's own choice.
     */
    AUTO,

    /** The GPU always (the owner's choice): a crash does not switch it off; without vision only if vision fails to load. */
    GPU,

    /** The CPU only, without the vision part (which runs on the GPU): the GPU is never touched. Only by hand (K52). */
    CPU,
}

/**
 * GOLOS K51/K52: the choice of the engine for the phone's model and the automatic protection after a native crash
 * (pure: [LocalModelFiles] keeps the [State], [LocalModel] applies it).
 *
 * K52 (realme RMX3851, ColorOS 16, Gemma 4 E4B): on the CPU a sandbox step took 99 s instead of 11 s and the process
 * reached 4–6 GB, so the protection no longer goes to the CPU. When the last death of the process was a native crash in
 * a local task on the GPU ([EngineVerdict.GPU_CRASH]) and the accelerator is «Авто», the next load is the GPU without
 * the vision part ([State.fallback]) and the owner is told once ([Notice.NO_VISION]). A crash on the GPU without vision
 * too brings a suggestion of «Авто (гибрид)» for long tasks ([Notice.HYBRID]) and keeps the GPU without vision. The
 * CPU is used only when the owner chose it; nothing ever switches to the cloud by itself (the cloud only with the
 * owner's yes, K42).
 */
object LocalAccel {
    /** One try to load: the main part on the GPU or the CPU, and the vision part (on the GPU) or not. */
    data class Attempt(val gpu: Boolean, val vision: Boolean) {
        /** «GPU + vision», «GPU», «CPU»: as the local model screen, S5 and the task mark show it. */
        val label: String get() = (if (gpu) "GPU" else "CPU") + if (vision) " + vision" else ""
    }

    /** What the owner is told once (in the next local task's reply and on the local model screen). */
    enum class Notice {
        /** K52: a crash on the GPU with vision: the GPU without vision from now on. */
        NO_VISION,

        /** K52: a crash on the GPU without vision too: «Авто (гибрид)» suggested, the GPU without vision kept. */
        HYBRID,

        /** K51: two crashes on the CPU (the owner's choice): «Авто (гибрид)» suggested. */
        HYBRID_CPU,

        /** K53: a crash during a step with a picture of the screen: vision off, the screen as a list of elements. */
        NO_VISION_IMAGE,
    }

    /**
     * What is kept: the choice; [fallback] — the protection holds the GPU without vision now (K52; in 0.6.9 it meant
     * the CPU, which is no longer used); the native crashes on the GPU without vision and on the CPU; a notice.
     * K53: [visionCrash] — the fallback came from a crash on a step with a picture of the screen (Settings says so and
     * offers to turn vision on again by hand).
     */
    data class State(
        val choice: Accelerator = Accelerator.AUTO,
        val fallback: Boolean = false,
        val cpuCrashes: Int = 0,
        val notice: Notice? = null,
        val noVisionCrashes: Int = 0,
        val visionCrash: Boolean = false,
    )

    /** Native crashes on the CPU after which «Авто (гибрид)» is suggested. */
    const val CPU_CRASHES_FOR_HYBRID = 2

    private val GPU_VISION = Attempt(gpu = true, vision = true)
    private val GPU_ONLY = Attempt(gpu = true, vision = false)
    private val CPU_ONLY = Attempt(gpu = false, vision = false)

    /** The tries, in order, for [state]: the first that loads is used. The CPU appears only when the owner chose it. */
    fun attempts(state: State): List<Attempt> = when (state.choice) {
        Accelerator.CPU -> listOf(CPU_ONLY)
        Accelerator.AUTO -> if (state.fallback) listOf(GPU_ONLY) else listOf(GPU_VISION, GPU_ONLY)
        Accelerator.GPU -> listOf(GPU_VISION, GPU_ONLY)
    }

    /** Whether the next load will use the CPU alone (only when the owner chose «CPU»). */
    fun onCpu(state: State): Boolean = attempts(state).none { it.gpu || it.vision }

    /**
     * The state after the last death of the process ([verdict]): «Авто» goes to the GPU without vision after a crash on
     * the GPU with vision, and suggests the hybrid brain (once) after a crash without vision; a forced «GPU» stays as the
     * owner set it. A crash on the CPU is counted, and the second one brings the hybrid suggestion. Never to the CPU.
     */
    fun after(state: State, verdict: EngineVerdict): State = when (verdict) {
        EngineVerdict.NONE -> state
        // K53: the crash came on a picture of the screen: vision off as after any crash on the GPU with vision, and
        // remembered as the reason (Settings: «Зрение отключено…», «Включить снова»). A forced «GPU» stays as set.
        EngineVerdict.IMAGE_CRASH -> when {
            state.choice != Accelerator.AUTO -> state
            !state.fallback -> state.copy(fallback = true, visionCrash = true, notice = Notice.NO_VISION_IMAGE)
            else -> after(state, EngineVerdict.GPU_CRASH)
        }
        EngineVerdict.GPU_CRASH -> when {
            state.choice != Accelerator.AUTO -> state
            !state.fallback -> state.copy(fallback = true, notice = Notice.NO_VISION)
            else -> {
                val n = state.noVisionCrashes + 1
                state.copy(noVisionCrashes = n, notice = if (n == 1) Notice.HYBRID else state.notice)
            }
        }
        EngineVerdict.CPU_CRASH -> {
            val n = state.cpuCrashes + 1
            state.copy(cpuCrashes = n, notice = if (n == CPU_CRASHES_FOR_HYBRID) Notice.HYBRID_CPU else state.notice)
        }
    }

    /** The owner picked [choice] in Settings: the protection and the count start over. */
    fun chosen(state: State, choice: Accelerator): State = State(choice = choice, notice = null)

    fun noticeText(n: Notice): String = when (n) {
        Notice.NO_VISION -> tr(
            "The model on the phone crashed on the GPU — it now runs on the GPU without reading pictures (the screen as text only). Settings can bring pictures back.",
            "휴대폰 모델이 GPU에서 멈췄어요 — 이제 그림 인식 없이 GPU로 작동해요(화면은 글자만). 설정에서 되돌릴 수 있어요.",
        )
        Notice.HYBRID -> tr(
            "The model on the phone crashed on the GPU again, without pictures too. For long tasks, try the brain «Auto (hybrid)» in Settings: the cloud is used only with your permission. It stays on the GPU without pictures; it never moves to the processor by itself.",
            "휴대폰 모델이 그림 인식 없이도 GPU에서 다시 멈췄어요. 긴 작업에는 설정에서 «자동(하이브리드)» 두뇌를 써 보세요. 클라우드는 허락할 때만 써요. 그림 없는 GPU를 그대로 쓰고, 프로세서로는 스스로 바꾸지 않아요.",
        )
        Notice.NO_VISION_IMAGE -> tr(
            "The model on the phone crashed on a picture of the screen — pictures are off now: the screen is read as a list of elements. You can turn them on again in the local model's settings.",
            "휴대폰 모델이 화면 그림에서 멈췄어요 — 이제 그림을 쓰지 않고 화면을 요소 목록으로 읽어요. 로컬 모델 설정에서 다시 켤 수 있어요.",
        )
        Notice.HYBRID_CPU -> tr(
            "The model on the phone crashed twice on the processor too. For long tasks, try the brain «Auto (hybrid)» in Settings: the cloud is used only with your permission.",
            "휴대폰 모델이 프로세서에서도 두 번 멈췄어요. 긴 작업에는 설정에서 «자동(하이브리드)» 두뇌를 써 보세요. 클라우드는 허락할 때만 써요.",
        )
    }

    /**
     * K72: the reply's line when a task runs in the safe mode: the model's last run crashed on the GPU without vision, so
     * this task goes on in no conversation (each step reads its input whole) and without «Короткие ответы»; never the CPU.
     */
    val safeModeText: String
        get() = tr(
            "The model's last run crashed — I turned on the safe mode: this task reads every step anew and without short replies. The model stays on the GPU without pictures; it never moves to the processor by itself.",
            "지난번 모델 실행이 멈췄어요 — 안전 모드를 켰어요: 이번 작업은 단계마다 처음부터 읽고 짧은 답변 없이 진행해요. 모델은 그림 없는 GPU에 그대로 있고, 프로세서로 스스로 바꾸지 않아요.",
        )

    fun choiceText(a: Accelerator): String = when (a) {
        Accelerator.AUTO -> tr("Auto", "자동")
        Accelerator.GPU -> "GPU"
        Accelerator.CPU -> "CPU"
    }

    val title: String get() = tr("Accelerator", "가속기")

    /** K52: the warning under «CPU» in Settings (measured on a realme RMX3851: 99 s a step instead of 11 s, PSS up to 6 GB). */
    val cpuWarning: String
        get() = tr(
            "Very slow (about 9 times) and much memory (up to 6 GB); the phone may close other apps.",
            "매우 느리고(약 9배) 메모리를 많이 써요(최대 6GB). 휴대폰이 다른 앱을 닫을 수 있어요.",
        )

    /** The setting in a few words for a report: «Авто», «Авто (GPU без vision после сбоя)», «GPU», «CPU». */
    fun settingText(state: State): String =
        choiceText(state.choice) + if (state.choice == Accelerator.AUTO && state.fallback) " (" + tr("GPU without vision after a crash", "멈춤 뒤 vision 없는 GPU") + ")" else ""

    /** K53: vision is off because the model crashed on a picture of the screen on this phone. */
    fun visionOff(state: State): Boolean = state.choice == Accelerator.AUTO && state.fallback && state.visionCrash

    /** K53: the line under the choice while [visionOff]. */
    val visionOffText: String
        get() = tr(
            "Vision is off: the model crashed on a picture of the screen on this phone.",
            "비전이 꺼져 있어요: 이 휴대폰에서 모델이 화면 그림을 읽다가 멈췄어요.",
        )

    /** K53: the button that turns vision on again by hand, and its warning. */
    val visionOnAgain: String get() = tr("Turn on again", "다시 켜기")
    val visionOnWarning: String
        get() = tr(
            "The model may crash again on a picture of the screen and close the app in the middle of a task. Turn vision on again?",
            "모델이 화면 그림에서 다시 멈춰 작업 중에 앱이 닫힐 수 있어요. 비전을 다시 켤까요?",
        )

    /** The line under the choice: what the next load will use and why. */
    fun stateText(state: State): String = when {
        visionOff(state) -> visionOffText
        state.choice == Accelerator.AUTO && state.fallback ->
            tr(
                "Now the GPU without reading pictures: the model crashed on the GPU. Choose «Auto» again to try pictures.",
                "지금은 그림 인식 없는 GPU: 모델이 GPU에서 멈췄어요. 그림을 다시 쓰려면 «자동»을 다시 고르세요.",
            )
        state.choice == Accelerator.AUTO ->
            tr(
                "The GPU with pictures; after a crash, the GPU without them. Never the processor by itself.",
                "그림 인식과 함께 GPU, 멈추면 그림 없이 GPU. 프로세서로는 스스로 바꾸지 않아요.",
            )
        state.choice == Accelerator.GPU -> tr("Always the GPU (faster); a crash does not switch it off.", "항상 GPU(더 빠름). 멈춰도 바꾸지 않아요.")
        else -> tr("The processor only, without screenshots.", "프로세서만, 스크린샷 없이.") + " " + cpuWarning
    }
}
