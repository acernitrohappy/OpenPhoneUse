package com.phoneuse.model.local

import com.phoneuse.crash.EngineVerdict
import com.phoneuse.i18n.tr

/** GOLOS K51, Settings › Local model › «Ускоритель»: where the phone's model runs. */
enum class Accelerator {
    /** The GPU first (with the vision part), the CPU when it fails to load; after a native crash on the GPU, the CPU. */
    AUTO,

    /** The GPU always (the owner's choice): a crash does not switch it off. */
    GPU,

    /** The CPU only, without the vision part (which runs on the GPU): the GPU is never touched. */
    CPU,
}

/**
 * GOLOS K51: the choice of the engine for the phone's model and the automatic protection after a native crash (pure:
 * [LocalModelFiles] keeps the [State], [LocalModel] applies it).
 *
 * On a realme GT 6 (ColorOS 16, Android 16) the process died natively three times while Gemma 4 ran on the GPU. So:
 * when the last death of the process was a native crash in a local task on the GPU ([EngineVerdict.TO_CPU]) and the
 * accelerator is «Авто», the next load goes to the CPU without vision, and the owner is told once. Two native crashes
 * on the CPU ([EngineVerdict.CPU_CRASH]) bring a suggestion of «Авто (гибрид)» for long tasks; nothing ever switches
 * to the cloud by itself (the cloud only with the owner's yes, K42).
 */
object LocalAccel {
    /** One try to load: the main part on the GPU or the CPU, and the vision part (on the GPU) or not. */
    data class Attempt(val gpu: Boolean, val vision: Boolean) {
        /** «GPU + vision», «CPU + vision», «CPU»: as the local model screen, S5 and the task mark show it. */
        val label: String get() = (if (gpu) "GPU" else "CPU") + if (vision) " + vision" else ""
    }

    /** What the owner is told once (in the next local task's reply and on the local model screen). */
    enum class Notice { TO_CPU, HYBRID }

    /** What is kept: the choice, whether the protection holds the CPU now, the native crashes on the CPU, a notice. */
    data class State(
        val choice: Accelerator = Accelerator.AUTO,
        val fallback: Boolean = false,
        val cpuCrashes: Int = 0,
        val notice: Notice? = null,
    )

    /** Native crashes on the CPU after which «Авто (гибрид)» is suggested. */
    const val CPU_CRASHES_FOR_HYBRID = 2

    /** The tries, in order, for [state]: the first that loads is used. */
    fun attempts(state: State): List<Attempt> = when {
        state.choice == Accelerator.CPU || (state.choice == Accelerator.AUTO && state.fallback) -> listOf(Attempt(gpu = false, vision = false))
        else -> listOf(Attempt(gpu = true, vision = true), Attempt(gpu = false, vision = true), Attempt(gpu = false, vision = false))
    }

    /** Whether the next load will use the CPU alone. */
    fun onCpu(state: State): Boolean = attempts(state).none { it.gpu || it.vision }

    /**
     * The state after the last death of the process ([verdict]): «Авто» goes to the CPU after a crash on the GPU (a
     * forced «GPU» stays as the owner set it); a crash on the CPU is counted, and the second one brings the hybrid
     * suggestion. Nothing changes for any other end.
     */
    fun after(state: State, verdict: EngineVerdict): State = when (verdict) {
        EngineVerdict.NONE -> state
        EngineVerdict.TO_CPU ->
            if (state.choice == Accelerator.AUTO && !state.fallback) state.copy(fallback = true, notice = Notice.TO_CPU) else state
        EngineVerdict.CPU_CRASH -> {
            val n = state.cpuCrashes + 1
            state.copy(cpuCrashes = n, notice = if (n == CPU_CRASHES_FOR_HYBRID) Notice.HYBRID else state.notice)
        }
    }

    /** The owner picked [choice] in Settings: the protection and the count start over. */
    fun chosen(state: State, choice: Accelerator): State = State(choice = choice, notice = null)

    fun noticeText(n: Notice): String = when (n) {
        Notice.TO_CPU -> tr(
            "The model on the phone crashed in GPU mode — switched to the processor. You can bring the GPU back in Settings.",
            "휴대폰 모델이 GPU 모드에서 멈췄어요 — 프로세서로 바꿨어요. 설정에서 GPU로 되돌릴 수 있어요.",
        )
        Notice.HYBRID -> tr(
            "The model on the phone crashed twice on the processor too. For long tasks, try the brain «Auto (hybrid)» in Settings: the cloud is used only with your permission.",
            "휴대폰 모델이 프로세서에서도 두 번 멈췄어요. 긴 작업에는 설정에서 «자동(하이브리드)» 두뇌를 써 보세요. 클라우드는 허락할 때만 써요.",
        )
    }

    fun choiceText(a: Accelerator): String = when (a) {
        Accelerator.AUTO -> tr("Auto", "자동")
        Accelerator.GPU -> "GPU"
        Accelerator.CPU -> "CPU"
    }

    val title: String get() = tr("Accelerator", "가속기")

    /** The setting in a few words for a report: «Авто», «Авто (процессор после сбоя GPU)», «GPU», «CPU». */
    fun settingText(state: State): String =
        choiceText(state.choice) + if (state.choice == Accelerator.AUTO && state.fallback) " (" + tr("processor after a GPU crash", "GPU 멈춤 뒤 프로세서") + ")" else ""

    /** The line under the choice: what the next load will use and why. */
    fun stateText(state: State): String = when {
        state.choice == Accelerator.AUTO && state.fallback ->
            tr("Now on the processor: the model crashed on the GPU. Choose «GPU» or «Auto» again to try the GPU.", "지금은 프로세서: 모델이 GPU에서 멈췄어요. GPU를 다시 쓰려면 «GPU»나 «자동»을 다시 고르세요.")
        state.choice == Accelerator.AUTO -> tr("The GPU first; the processor if the GPU fails or crashes.", "먼저 GPU, GPU가 안 되거나 멈추면 프로세서.")
        state.choice == Accelerator.GPU -> tr("Always the GPU (faster); a crash does not switch it off.", "항상 GPU(더 빠름). 멈춰도 바꾸지 않아요.")
        else -> tr("The processor only: slower, without screenshots, never touches the GPU.", "프로세서만: 더 느리고 스크린샷 없이, GPU를 쓰지 않아요.")
    }
}
