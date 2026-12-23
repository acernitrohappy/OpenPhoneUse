package com.phoneuse.diagnostics

import com.phoneuse.i18n.tr
import java.util.Locale

/** What the check's screen says: the step being run (announced by TalkBack) and the report as readable text. */
object DiagnosticText {
    /** Every control's label (TalkBack reads these; DiagnosticsScreenAccessibilityTest checks the screen uses them). */
    val title: String get() = tr("Check model and voice", "모델과 음성 점검")
    val entrySub: String get() = tr("Measures the local model and voice on this phone; nothing is sent", "이 휴대폰의 로컬 모델과 음성을 재요. 아무것도 보내지 않아요")
    val back: String get() = tr("Back", "뒤로")
    val start: String get() = tr("Start the check", "점검 시작")
    val again: String get() = tr("Check again", "다시 점검")
    val share: String get() = tr("Share the report", "보고서 공유")
    val say: String get() = tr("Say: «Люцирион, поставь будильник на семь утра»", "말하기: «Люцирион, поставь будильник на семь утра»")
    val intro: String get() = tr(
        "The app loads the local model on the GPU and on the CPU, measures how fast it reads and writes, lets it choose " +
            "a tool for five test commands (nothing is done), and checks speech recognition and the voice. It takes " +
            "about 5 to 10 minutes; keep the app open. Nothing is sent, no setting is changed and nothing is removed. " +
            "The report has only figures about the phone and the models; you can share it when it is done.",
        "앱이 로컬 모델을 GPU와 CPU에서 불러와 읽기·쓰기 속도를 재고, 시험 명령 다섯 개에 맞는 도구를 고르게 해요(실행은 안 해요). " +
            "음성 인식과 음성도 확인해요. 5~10분쯤 걸리니 앱을 열어 두세요. 아무것도 보내지 않고 설정을 바꾸거나 지우지 않아요. " +
            "보고서에는 휴대폰과 모델에 관한 수치만 있고, 끝나면 공유할 수 있어요.",
    )
    val listening: String get() = tr("Listening… say the phrase now", "듣는 중… 지금 말해 주세요")
    val noListener: String get() = tr(
        "No offline recognizer on this phone: download a voice model in Settings first",
        "이 휴대폰에 오프라인 인식기가 없어요. 먼저 설정에서 음성 모델을 내려받아 주세요",
    )
    val noMicrophone: String get() = tr("The app may not use the microphone: allow it in Phone permissions", "앱이 마이크를 쓸 수 없어요. 폰 권한에서 허용해 주세요")
    val startCpu: String get() = tr("Check without the GPU", "GPU 없이 점검")

    /** Said when the screen opens after a check that did not finish (the app closed in the middle). */
    fun previousStop(at: DiagnosticStep): String =
        tr(
            "The last check stopped at step ${at.ordinal + 1} (${step(at)}). We recommend checking without the GPU",
            "지난 점검이 ${at.ordinal + 1}단계(${step(at)})에서 멈췄어요. GPU 없이 점검하는 것을 권해요",
        )

    val shareTitle: String get() = tr("Lucirion Voice check report", "Lucirion Voice 점검 보고서")
    val stopped: String get() = tr("The check stopped: ", "점검이 멈췄어요: ")

    /** The labels above, for the accessibility test. */
    fun labels(): List<String> = listOf(title, entrySub, back, start, startCpu, again, share, say, intro, listening, noListener, noMicrophone, shareTitle, stopped)

    fun step(step: DiagnosticStep): String = when (step) {
        DiagnosticStep.DEVICE -> tr("Reading the phone's details", "휴대폰 정보를 읽는 중")
        DiagnosticStep.MODEL_LOAD_GPU -> tr("Loading the model on the GPU", "GPU에서 모델을 불러오는 중")
        DiagnosticStep.MODEL_READ_GPU -> tr("Measuring reading speed on the GPU", "GPU에서 읽기 속도를 재는 중")
        DiagnosticStep.MODEL_TOOLS_GPU -> tr("Checking tool choice on the GPU", "GPU에서 도구 선택을 확인하는 중")
        DiagnosticStep.MODEL_LOAD_CPU -> tr("Loading the model on the CPU", "CPU에서 모델을 불러오는 중")
        DiagnosticStep.MODEL_READ_CPU -> tr("Measuring reading speed on the CPU", "CPU에서 읽기 속도를 재는 중")
        DiagnosticStep.MODEL_TOOLS_CPU -> tr("Checking tool choice on the CPU", "CPU에서 도구 선택을 확인하는 중")
        DiagnosticStep.SPEECH -> tr("Checking speech recognition", "음성 인식을 확인하는 중")
        DiagnosticStep.VOICE -> tr("Checking the voice", "음성을 확인하는 중")
        DiagnosticStep.ON_DEVICE -> tr("Checking the system's offline recognizer", "시스템 오프라인 인식기를 확인하는 중")
        DiagnosticStep.DONE -> tr("The check is done", "점검이 끝났어요")
    }

    /** "Step 3 of 11: …", for the progress line and TalkBack. */
    fun progress(step: DiagnosticStep): String =
        tr("Step ${step.ordinal + 1} of ${DiagnosticStep.entries.size}: ", "${DiagnosticStep.entries.size}단계 중 ${step.ordinal + 1}단계: ") + step(step)

    fun status(s: CheckStatus): String = when (s) {
        CheckStatus.OK -> tr("works", "정상")
        CheckStatus.FAILED -> tr("failed", "실패")
        CheckStatus.TIMEOUT -> tr("took too long", "시간 초과")
        CheckStatus.SKIPPED -> tr("not checked", "확인 안 함")
    }

    /** A short readable summary of [r]; the JSON with every figure goes after it when shared. */
    fun summary(r: DiagnosticReport): String = buildString {
        val d = r.device
        appendLine(tr("Lucirion Voice check of model and voice", "Lucirion Voice 모델·음성 점검"))
        appendLine("${d.manufacturer} ${d.model}, Android ${d.androidRelease} (API ${d.sdk})" + (d.soc?.let { ", $it" } ?: ""))
        appendLine(tr("Memory: ${d.memoryTotalMb} MB, free ${d.memoryAvailableMb} MB; storage free ${d.storageFreeMb} MB", "메모리: ${d.memoryTotalMb} MB, 여유 ${d.memoryAvailableMb} MB; 저장공간 여유 ${d.storageFreeMb} MB"))
        appendLine("OpenCL: " + if (d.openClLibraries.isEmpty()) tr("not found", "없음") else tr("found", "있음"))
        appendLine()
        val m = r.model
        appendLine(tr("Local model: ", "로컬 모델: ") + (m.variant ?: "—") + " — " + status(m.status))
        for (b in listOfNotNull(m.gpu, m.cpu)) {
            append("  ${b.backend}: ").append(status(b.status))
            b.loadMs?.let { append(tr(", loaded in ", ", 불러오기 ") + seconds(it)) }
            appendLine()
            for (p in b.prompts) {
                append("    ~${p.targetTokens}: ")
                if (p.status != CheckStatus.OK) {
                    appendLine(status(p.status))
                    continue
                }
                appendLine(
                    tr("reading ", "읽기 ") + (p.prefillTokensPerSecond?.let { num(it) } ?: "—") + tr(" tok/s, writing ", " 토큰/초, 쓰기 ") +
                        (p.decodeTokensPerSecond?.let { num(it) } ?: "—") + tr(" tok/s, first word ", " 토큰/초, 첫 단어 ") +
                        (p.timeToFirstTokenMs?.let { seconds(it) } ?: "—"),
                )
            }
        }
        if (m.tools.isNotEmpty()) {
            appendLine(tr("  Tool choice: ${m.toolsMatched} of ${m.tools.size} right", "  도구 선택: ${m.tools.size}개 중 ${m.toolsMatched}개 맞음"))
            for (t in m.tools) appendLine("    «${t.command}» → " + (t.chosen ?: status(t.status).takeIf { t.status != CheckStatus.OK } ?: tr("no tool", "도구 없음")) + if (t.matched) " ✓" else " ✗")
        }
        m.memoryPeakMb?.let { appendLine(tr("  App memory at most: $it MB", "  앱 메모리 최대: $it MB")) }
        appendLine()
        val s = r.speech
        appendLine(tr("Speech recognition: ", "음성 인식: ") + (s.engine ?: "—") + " — " + status(s.status))
        s.sample?.let { appendLine(tr("  Recording: «", "  녹음: «") + (it.heard ?: "") + "» " + percent(it.wordsMatched) + (it.recognizeMs?.let { ms -> ", " + seconds(ms) } ?: "")) }
        s.spoken?.let { appendLine(tr("  Your phrase: «", "  말한 문장: «") + (it.heard ?: "") + "» " + percent(it.wordsMatched)) }
        val v = r.voice
        appendLine(
            tr("Voice: ", "음성: ") + status(v.status) +
                (v.timeToFirstAudioMs?.let { tr(", sound after ", ", 소리까지 ") + seconds(it) } ?: "") +
                (v.realTimeFactor?.let { ", RTF ${num(it)}" } ?: ""),
        )
        val o = r.onDeviceRecognizer
        appendLine(tr("System offline recognizer: ", "시스템 오프라인 인식기: ") + if (o.available) tr("available", "있음") else tr("not available", "없음"))
        if (!r.gpuTried) appendLine(tr("Checked without the GPU", "GPU 없이 점검함"))
        r.previousStopAt?.let { name ->
            val stopped = DiagnosticStep.entries.firstOrNull { it.name == name }
            appendLine(tr("The last check stopped at step ", "지난 점검이 멈춘 단계: ") + (r.previousStopStep ?: "?") + (stopped?.let { " (${step(it)})" } ?: ""))
        }
        appendLine(tr("The check took ", "점검 시간 ") + seconds(r.durationMs))
    }

    /** What is shared: the summary, then every figure as JSON. */
    fun shareText(r: DiagnosticReport): String = summary(r) + "\n" + r.toJson()

    private fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f", ms / 1000.0) + tr(" s", "초")

    private fun num(v: Double): String = String.format(Locale.ROOT, "%.1f", v)

    private fun percent(v: Double?): String = v?.let { "${Math.round(it * 100)}%" } ?: ""
}
