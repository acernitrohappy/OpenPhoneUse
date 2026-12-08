package com.phoneuse.diagnostics

import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.model.ModelClient
import com.phoneuse.model.ModelTurn
import com.phoneuse.model.TokenEstimate
import com.phoneuse.model.ToolSpec
import com.phoneuse.speed.SpeedReport
import java.util.Locale

/**
 * GOLOS K62, «S8 Скорость» in the self-check: S5's sandbox task ([ModelSandbox.GOAL], ten made-up screens, nothing
 * of the real phone) done two ways in the agent's own loop — (а) the phone's model decides every step, as now; (б)
 * code decides every step ([CodeModel], no neural network at all) — and the time and model calls of both compared;
 * plus the phone's model on a short prompt: time to the first token and tokens per second. (в), ready skills, is
 * left out while this branch has none.
 */
object SpeedBench {
    /** The short prompt of the first-token probe. */
    const val PROBE_SYSTEM = "Ты помощник. Отвечай коротко."
    const val PROBE_USER = "Скажи одно короткое предложение о погоде."

    /** One way of doing the task: [ms] in all, [modelMs] of it in the model, [steps] decisions, [modelCalls] of the model. */
    data class Run(
        val ms: Long,
        val modelMs: Long,
        val steps: Int,
        val modelCalls: Int,
        val ok: Boolean,
        /** The phone's model only: conversations opened (each a full prefill) and steps that went on in the open one. */
        val prefills: Int? = null,
        val reused: Int? = null,
        val failure: String? = null,
    )

    /** The short prompt: first output after [ttftMs], the whole reply after [totalMs], [outChars] characters of it. */
    data class Probe(val ttftMs: Long?, val totalMs: Long, val outChars: Int, val outText: String = "") {
        /** Estimated tokens of the reply (no tokenizer outside the engine; about 3 characters a token). */
        val outTokens: Int get() = if (outText.isNotEmpty()) TokenEstimate.tokens(outText) else outChars / 3 + 1

        /** Decode speed: the reply's tokens over the time after the first one; null when it cannot be told. */
        val tokensPerSecond: Double?
            get() {
                val decodeMs = totalMs - (ttftMs ?: return null)
                if (decodeMs <= 0 || outTokens <= 1) return null
                return (outTokens - 1) * 1000.0 / decodeMs
            }
    }

    /** The report's lines for S8. [model] null: no model on the phone (or it failed to load); [reuse] the setting. */
    fun text(code: Run, model: Run?, probe: Probe?, reuse: Boolean, modelNote: String? = null): String = buildString {
        appendLine(tr("S8 · Speed (sandbox, the same task two ways)", "S8 · 속도 (샌드박스, 같은 작업을 두 가지로)"))
        appendLine(tr("Task", "작업") + ": " + ModelSandbox.GOAL)
        appendLine(runLine(tr("(b) code without the model", "(б) 모델 없는 코드"), code))
        if (model != null) {
            appendLine(runLine(tr("(a) the model at every step", "(а) 단계마다 모델"), model))
            model.prefills?.let { p ->
                appendLine(
                    "  " + tr(
                        "full prefills: $p of ${model.modelCalls} model calls; reused after a shortened screen: ${model.reused ?: 0}; context reuse: ${onOff(reuse)}",
                        "전체 prefill: 모델 호출 ${model.modelCalls}번 중 ${p}번; 줄인 화면 뒤 재사용: ${model.reused ?: 0}; 맥락 재사용: ${onOff(reuse)}",
                    ),
                )
            }
            if (code.ms > 0 && model.ms > 0) {
                val times = model.ms.toDouble() / code.ms
                appendLine(
                    tr(
                        "The model's way is ${fmt(times)}× slower; the model is ${percent(model.modelMs, model.ms)}% of its time.",
                        "모델 방식이 ${fmt(times)}배 느려요; 그 시간의 ${percent(model.modelMs, model.ms)}%가 모델이에요.",
                    ),
                )
            }
        } else {
            appendLine(tr("(a) the model at every step: skipped", "(а) 단계마다 모델: 건너뜀") + (modelNote?.let { " — $it" } ?: ""))
        }
        appendLine(tr("(c) ready skills: none in this version — skipped", "(в) 준비된 기술: 이 버전에는 없음 — 건너뜀"))
        if (probe != null) {
            append(tr("Short prompt: first token ", "짧은 프롬프트: 첫 토큰 "))
            append(probe.ttftMs?.let { SpeedReport.seconds(it) } ?: "—")
            append(tr(", the whole reply ", ", 전체 답 ")).append(SpeedReport.seconds(probe.totalMs))
            append(", ≈").append(probe.outTokens).append(' ').append(tr("tokens", "토큰"))
            probe.tokensPerSecond?.let { append(", ≈").append(fmt(it)).append(' ').append(tr("tokens/s", "토큰/초")) }
            appendLine()
        }
    }.trimEnd()

    private fun runLine(label: String, r: Run): String = buildString {
        append(label).append(": ").append(SpeedReport.seconds(r.ms))
        append(", ").append(tr("steps", "단계")).append(' ').append(r.steps)
        append(", ").append(tr("model calls", "모델 호출")).append(' ').append(r.modelCalls)
        append(", ").append(if (r.ok) tr("task done", "작업 완료") else tr("task not done", "작업 실패"))
        r.failure?.let { append(" (").append(it.take(80)).append(')') }
    }

    private fun onOff(v: Boolean) = if (v) tr("on", "켜짐") else tr("off", "꺼짐")
    private fun fmt(v: Double) = String.format(Locale.ROOT, "%.1f", v).replace('.', ',')
    private fun percent(part: Long, whole: Long) = if (whole <= 0) 0 else Math.round(part * 100.0 / whole).toInt()
}

/**
 * GOLOS K62, S8 (б): code in place of the model for [ModelSandbox.GOAL] on [SandboxDevice]: it reads the screen the
 * loop gave and calls the tool the task needs next (open the app, tap «О телефоне», tap «Версия Android», finish with
 * the version read off the screen). It sends nothing anywhere; [calls] counts its decisions.
 */
class CodeModel : ModelClient {
    @Volatile var calls = 0
        private set

    override suspend fun next(instructions: String, input: List<InputItem>, tools: List<ToolSpec>, onTextDelta: (String) -> Unit): ModelTurn {
        calls++
        val (name, args) = SandboxScript.next(SandboxScript.latestScreen(input))
        return ModelTurn(null, listOf(InputItem.FunctionCall("code_$calls", name, args)), usage = null)
    }
}

/** S8 (б): the next tool call for the sandbox task, from the screen text the model would read. */
object SandboxScript {
    /** The newest screen in [input] (a tool output or a message with «# Screen»), or null when none was read yet. */
    fun latestScreen(input: List<InputItem>): String? {
        for (item in input.asReversed()) {
            val text = when (item) {
                is InputItem.FunctionOutput -> item.output
                is InputItem.UserText -> item.text
                else -> null
            } ?: continue
            if ("# Screen" in text) return text
        }
        return null
    }

    /** The element [label] (quoted exactly) has on [screen]: «[3] TextView "О телефоне" clickable…». */
    fun index(screen: String, label: String): Int? =
        Regex("""\[(\d+)][^\n"]*"${Regex.escape(label)}"""").find(screen)?.groupValues?.get(1)?.toIntOrNull()

    fun next(screen: String?): Pair<String, String> {
        if (screen == null) return "get_screen" to "{}"
        Regex("""Версия Android: (\d+)""").find(screen)?.let { m ->
            return "finish" to """{"summary":"Версия Android: ${m.groupValues[1]}","success":true}"""
        }
        index(screen, "Версия Android")?.let { return "tap" to """{"index":$it}""" }
        index(screen, "О телефоне")?.let { return "tap" to """{"index":$it}""" }
        return "open_app" to """{"name":"${SandboxDevice.LABEL}"}"""
    }
}
