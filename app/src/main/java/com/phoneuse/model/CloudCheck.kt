package com.phoneuse.model

import com.phoneuse.i18n.tr
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * GOLOS K55, Settings › Cloud › «Проверить Gemini»: one short request, no screen, no history. It tells whether the model
 * answered, how fast, which model id, whether it can call tools (one test tool call; the agent cannot work without it)
 * and, on an error, its code and reason.
 */
object CloudCheck {
    const val TOOL = "ping"

    data class Result(
        val answered: Boolean,
        val ms: Long,
        val model: String,
        /** Whether the answer was the test tool call; null when nothing came back. */
        val tools: Boolean?,
        val status: Int? = null,
        val reason: CloudWait.Reason? = null,
        val error: String? = null,
        /** A model the key can use, when [model] was refused. */
        val suggested: String? = null,
    )

    val TOOL_SPEC = ToolSpec(
        TOOL,
        "Connection test. Call it with ok=true.",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { putJsonObject("ok") { put("type", "boolean") } }
            putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("ok")) }
        },
    )

    private const val PROMPT = "This is a connection test. Call the tool ping with {\"ok\": true}. Do not write anything else."

    suspend fun run(
        client: ModelClient,
        model: String,
        timeoutMs: Long = CloudWait.Limits().firstByteMs,
        suggest: (suspend (failed: String) -> String?)? = null,
    ): Result {
        val started = System.nanoTime()
        fun ms() = (System.nanoTime() - started) / 1_000_000
        return try {
            val turn = withTimeoutOrNull(timeoutMs) { client.next(PROMPT, listOf(InputItem.UserText("ping")), listOf(TOOL_SPEC)) {} }
                ?: return Result(false, ms(), model, null, reason = CloudWait.Reason.NO_ANSWER)
            Result(true, ms(), model, turn.calls.any { it.name == TOOL })
        } catch (e: ModelException) {
            val reason = CloudWait.classify(e)
            val other = if (reason == CloudWait.Reason.MODEL_UNAVAILABLE && suggest != null) runCatching { suggest(model) }.getOrNull() else null
            Result(false, ms(), model, null, e.status, reason, e.message, other)
        }
    }

    /** The result as the settings show it, one fact per line. */
    fun describe(r: Result, provider: String): String {
        val secs = String.format(java.util.Locale.ROOT, "%.1f", r.ms / 1000.0)
        if (r.answered) {
            val tools = if (r.tools == true) tr("tools: yes", "도구: 예") else tr("tools: no — the agent cannot work with this model", "도구: 아니요 — 이 모델로는 에이전트가 일할 수 없어요")
            return listOf(
                tr("✓ $provider answered in $secs s", "✓ $provider 응답 ${secs}초"),
                tr("Model: ${r.model}", "모델: ${r.model}"),
                tools,
            ).joinToString("\n")
        }
        val head = when (r.reason) {
            CloudWait.Reason.NO_ANSWER -> tr("✗ No answer from $provider in $secs s", "✗ $provider 가 ${secs}초 동안 답하지 않았어요")
            else -> tr("✗ Error ${r.status ?: "—"} (${why(r.reason)})", "✗ 오류 ${r.status ?: "—"} (${why(r.reason)})")
        }
        return listOfNotNull(
            head,
            tr("Model: ${r.model}", "모델: ${r.model}"),
            r.error?.take(200),
            r.suggested?.let { tr("Available for this key: $it", "이 키로 쓸 수 있는 모델: $it") },
        ).joinToString("\n")
    }

    private fun why(r: CloudWait.Reason?): String = when (r) {
        CloudWait.Reason.RATE_MINUTE -> tr("limit per minute", "분당 한도")
        CloudWait.Reason.RATE_DAY -> tr("limit per day", "하루 한도")
        CloudWait.Reason.OVERLOADED -> tr("server overloaded", "서버 과부하")
        CloudWait.Reason.NETWORK -> tr("no connection", "연결 없음")
        CloudWait.Reason.MODEL_UNAVAILABLE -> tr("model not available", "모델을 쓸 수 없음")
        CloudWait.Reason.AUTH -> tr("wrong key", "잘못된 키")
        else -> tr("other", "기타")
    }
}
