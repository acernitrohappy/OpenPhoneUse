package com.phoneuse.speed

import com.phoneuse.i18n.tr
import java.util.Locale

/**
 * GOLOS K62, the «Скорость» screen and its report: averages by the kind of task, the share of each stage and the
 * bottleneck (the stage with the largest share of all the time measured). The report has numbers and kinds only;
 * a task's first characters go in only when [text]'s includePhrase is on (the owner's «включать формулировку»).
 */
object SpeedReport {
    /** One part of a task's bar: [stage] or, for null, the time no stage accounts for. */
    data class Part(val stage: Stage?, val ms: Long, val percent: Int)

    /** [p]'s time by stage, largest first, with whole percents of the whole (other time included). */
    fun parts(p: TaskProfile): List<Part> {
        val raw = Stage.entries.mapNotNull { s -> p.stages[s]?.takeIf { it > 0 }?.let { s to it } } +
            listOfNotNull(p.otherMs.takeIf { it > 0 }?.let { null to it })
        val sum = raw.sumOf { it.second }
        if (sum <= 0) return emptyList()
        return raw.map { (s, ms) -> Part(s, ms, percent(ms, sum)) }.sortedByDescending { it.ms }
    }

    /** The averages of one kind of task. */
    data class Average(
        val route: RouteKind,
        val tasks: Int,
        val totalMs: Long,
        val stages: Map<Stage, Long>,
        val modelCalls: Double,
        val steps: Double,
        val done: Int,
        val ttftMs: Long?,
    ) {
        val slowest: Stage? get() = stages.filterValues { it > 0 }.maxByOrNull { it.value }?.key
    }

    /** The averages by kind (quick, phone, computer, cloud), in that order; a kind without tasks is left out. */
    fun averages(profiles: List<TaskProfile>): List<Average> = RouteKind.entries.mapNotNull { r ->
        val list = profiles.filter { it.route == r }
        if (list.isEmpty()) return@mapNotNull null
        val n = list.size
        val stages = LinkedHashMap<Stage, Long>()
        for (s in Stage.entries) {
            val have = list.mapNotNull { it.stages[s] }
            if (have.isNotEmpty()) stages[s] = have.sum() / n
        }
        val ttfts = list.mapNotNull { it.ttftMs }
        Average(
            route = r,
            tasks = n,
            totalMs = list.sumOf { it.totalMs } / n,
            stages = stages,
            modelCalls = list.sumOf { it.modelCalls }.toDouble() / n,
            steps = list.sumOf { it.steps }.toDouble() / n,
            done = list.count { it.end == TaskEnd.DONE },
            ttftMs = if (ttfts.isEmpty()) null else ttfts.sum() / ttfts.size,
        )
    }

    /** The bottleneck: the stage with the largest share of all the stage time of [profiles]. */
    data class Bottleneck(val stage: Stage, val percent: Int, val ms: Long)

    fun bottleneck(profiles: List<TaskProfile>): Bottleneck? {
        val sums = java.util.EnumMap<Stage, Long>(Stage::class.java)
        for (p in profiles) for ((s, ms) in p.stages) if (ms > 0) sums[s] = (sums[s] ?: 0) + ms
        val all = sums.values.sum()
        val top = sums.maxByOrNull { it.value } ?: return null
        if (all <= 0) return null
        return Bottleneck(top.key, percent(top.value, all), top.value)
    }

    /** What usually helps when [stage] is the bottleneck: a hypothesis to check, not a promise. */
    fun hint(stage: Stage): String = when (stage) {
        Stage.MODEL -> tr(
            "Fewer model steps: quick commands and ready actions without the model; a shorter input; reusing the context (Settings below).",
            "모델 단계를 줄이기: 모델 없는 빠른 명령과 준비된 동작, 더 짧은 입력, 맥락 재사용(아래 설정).",
        )
        Stage.READ -> tr(
            "Reading the screen: no screenshot when the model does not see pictures; a smaller screen list.",
            "화면 읽기: 모델이 그림을 보지 않으면 스크린샷 없이, 더 작은 화면 목록.",
        )
        Stage.SETTLE -> tr(
            "Waiting for the screen: Settings › Control speed «Fast» gives up the wait sooner.",
            "화면 대기: 설정 › 조작 속도 «빠르게»는 더 일찍 기다림을 끝내요.",
        )
        Stage.ACTION -> tr("The actions themselves: opening apps takes the longest.", "동작 자체: 앱 열기가 가장 오래 걸려요.")
        Stage.ROUTE -> tr(
            "Routing: waiting for the paired computer or loading the phone's model.",
            "경로 선택: 연결된 컴퓨터를 기다리거나 휴대폰 모델을 불러오는 시간.",
        )
        Stage.CHECK -> tr("The result check asks the model once more.", "결과 확인은 모델에 한 번 더 물어요.")
        Stage.ASR -> tr("Speech recognition: a local recognizer or a shorter phrase.", "음성 인식: 로컬 인식기나 더 짧은 문장.")
        Stage.TTS -> tr("The voice reply: the local voice starts later than the system one.", "음성 답: 로컬 음성은 시스템 음성보다 늦게 시작해요.")
    }

    /** [ms] as seconds with one decimal: «12,4 с». */
    fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f", ms / 1000.0).replace('.', ',') + " " + tr("s", "초")

    private fun percent(part: Long, whole: Long): Int = if (whole <= 0) 0 else Math.round(part * 100.0 / whole).toInt()

    private fun stagesLine(stages: Map<Stage, Long>, whole: Long): String =
        stages.filterValues { it > 0 }.entries.sortedByDescending { it.value }
            .joinToString(", ") { (s, ms) -> "${s.title} ${seconds(ms)} (${percent(ms, whole)}%)" }

    /** One task's line in the report and on the screen: kind, end, time, steps and calls, its largest stages. */
    fun taskLine(p: TaskProfile, includePhrase: Boolean): String = buildString {
        append(p.route.title).append(" · ").append(p.end.title).append(" · ").append(seconds(p.totalMs))
        if (p.steps > 0) append(" · ").append(tr("steps", "단계")).append(' ').append(p.steps)
        append(" · ").append(tr("model calls", "모델 호출")).append(' ').append(p.modelCalls)
        if (p.voice) append(" · ").append(tr("voice", "음성"))
        if (includePhrase) p.phrase?.takeIf { it.isNotBlank() }?.let { append(" · «").append(it).append('»') }
    }

    /**
     * The shared report: [profiles] newest first. Without [includePhrase] it has no words of any task; [header]
     * lines (the app's version, the phone's model) go first.
     */
    fun text(profiles: List<TaskProfile>, includePhrase: Boolean, header: List<String> = emptyList()): String = buildString {
        appendLine(tr("Lucirion Voice · Speed", "Lucirion Voice · 속도"))
        header.forEach { appendLine(it) }
        appendLine(tr("Tasks measured: ${profiles.size}", "측정한 작업: ${profiles.size}"))
        if (profiles.isEmpty()) return@buildString
        bottleneck(profiles)?.let { b ->
            appendLine(tr("Bottleneck: ${b.stage.title} — ${b.percent}% of the time measured", "병목: ${b.stage.title} — 측정 시간의 ${b.percent}%"))
            appendLine("  " + hint(b.stage))
        }
        appendLine()
        appendLine(tr("Average by kind:", "종류별 평균:"))
        for (a in averages(profiles)) {
            append("- ").append(a.route.title).append(": ").append(a.tasks).append(' ').append(tr("tasks", "개"))
            append(", ").append(seconds(a.totalMs))
            append(", ").append(tr("done", "완료")).append(' ').append(a.done).append('/').append(a.tasks)
            append(", ").append(tr("model calls", "모델 호출")).append(' ').append(String.format(Locale.ROOT, "%.1f", a.modelCalls))
            a.ttftMs?.let { append(", ").append(tr("first token", "첫 토큰")).append(' ').append(seconds(it)) }
            appendLine()
            stagesLine(a.stages, a.stages.values.sum()).takeIf { it.isNotEmpty() }?.let { appendLine("  $it") }
        }
        appendLine()
        appendLine(tr("Last tasks:", "최근 작업:"))
        for (p in profiles) {
            appendLine("- " + taskLine(p, includePhrase))
            val parts = parts(p).joinToString(", ") { (s, ms, pc) -> "${s?.title ?: tr("other", "기타")} ${seconds(ms)} ($pc%)" }
            if (parts.isNotEmpty()) appendLine("  $parts")
            val extra = listOfNotNull(
                p.brain,
                p.ttftMs?.let { tr("first token", "첫 토큰") + " " + seconds(it) },
                p.tokensIn?.let { (if (p.tokensEstimated) "≈" else "") + tr("tokens in", "입력 토큰") + " " + it },
                p.tokensOut?.let { tr("tokens out", "출력 토큰") + " " + it },
                p.chargeUah?.let { tr("battery", "배터리") + " " + it / 1000 + " " + tr("mAh", "mAh") },
                p.peakMb?.let { tr("memory peak", "메모리 최대") + " " + it + " MB" },
            )
            if (extra.isNotEmpty()) appendLine("  " + extra.joinToString(" · "))
        }
    }.trimEnd()
}
