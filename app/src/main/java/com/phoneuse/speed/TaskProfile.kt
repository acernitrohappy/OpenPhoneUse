package com.phoneuse.speed

import com.phoneuse.i18n.tr

/*
 * GOLOS K62 «Измерение скорости»: where one task's time went, kept on the phone (the last [SpeedLog.MAX] tasks).
 * Only numbers and kinds: never the task's words, the screen, the reply or a contact. The first characters of the
 * task are kept only while the owner's «включать формулировку» is on (off by default), see [TaskProfile.phrase].
 */

/** The stages of a task, in the order they happen. */
enum class Stage(val code: String) {
    /** Speech recognition: from the end of speech to the recognized text (spoken tasks only). */
    ASR("asr"),

    /** Routing: from the message to the first model call or the quick command (choosing the brain, memories, history). */
    ROUTE("route"),

    /** Getting data: reading the screen tree and taking its screenshot. */
    READ("read"),

    /** The model's calls (all steps). */
    MODEL("model"),

    /** The actions themselves: gestures, text, keys, opening apps. */
    ACTION("action"),

    /** Waiting for the screen to change after an action (settle). */
    SETTLE("settle"),

    /** Checking the claimed result (ResultCheck). */
    CHECK("check"),

    /** Reading the reply aloud: from the request to the start of speech. */
    TTS("tts");

    val title: String
        get() = when (this) {
            ASR -> tr("Speech recognition", "음성 인식")
            ROUTE -> tr("Routing", "경로 선택")
            READ -> tr("Reading the screen", "화면 읽기")
            MODEL -> tr("Model", "모델")
            ACTION -> tr("Action", "동작")
            SETTLE -> tr("Waiting for the screen", "화면 대기")
            CHECK -> tr("Result check", "결과 확인")
            TTS -> tr("Voice reply", "음성 답")
        }

    companion object {
        fun of(code: String): Stage? = entries.firstOrNull { it.code == code }
    }
}

/** Who did the task: the code alone (quick command), the phone's model, the paired computer, the cloud, or nobody. */
enum class RouteKind(val code: String) {
    QUICK("quick"), PHONE("phone"), COMPUTER("pc"), CLOUD("cloud"), NONE("none");

    val title: String
        get() = when (this) {
            QUICK -> tr("Quick commands", "빠른 명령")
            PHONE -> tr("Phone model", "휴대폰 모델")
            COMPUTER -> tr("Computer", "컴퓨터")
            CLOUD -> tr("Cloud", "클라우드")
            NONE -> tr("No brain", "두뇌 없음")
        }

    companion object {
        fun of(code: String): RouteKind = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/** How the task ended. */
enum class TaskEnd(val code: String) {
    DONE("done"), PARTIAL("partial"), FAILED("failed"), CANCELLED("cancelled");

    val title: String
        get() = when (this) {
            DONE -> tr("done", "완료")
            PARTIAL -> tr("partly", "일부")
            FAILED -> tr("not done", "실패")
            CANCELLED -> tr("stopped", "중지")
        }

    companion object {
        fun of(code: String): TaskEnd = entries.firstOrNull { it.code == code } ?: FAILED
    }
}

/**
 * One task's profile. [stages] in milliseconds (a stage that did not happen is absent); [totalMs] from the message to
 * the end of the run (the voice reply comes after it and is not in it); [modelCalls] calls of the model, [steps] agent
 * steps; [ttftMs] the first model call's time to its first output, [tokensIn]/[tokensOut] the model's tokens (as the
 * provider reports them, or estimated for the phone's model, see [tokensEstimated]); [brain] the engine in a few words
 * («GPU», «CPU + vision», a cloud provider's name); [chargeUah] the battery charge it took (µAh, null when unknown);
 * [peakMb] the app's highest resident memory seen during the task; [voice] the task was spoken; [phrase] the first
 * [PHRASE_CHARS] characters of the task, only when the owner allowed it.
 */
data class TaskProfile(
    val at: Long,
    val route: RouteKind,
    val end: TaskEnd,
    val totalMs: Long,
    val stages: Map<Stage, Long>,
    val modelCalls: Int = 0,
    val steps: Int = 0,
    val ttftMs: Long? = null,
    val tokensIn: Int? = null,
    val tokensOut: Int? = null,
    val tokensEstimated: Boolean = false,
    val brain: String? = null,
    val chargeUah: Long? = null,
    val peakMb: Long? = null,
    val voice: Boolean = false,
    val phrase: String? = null,
) {
    /** The stage with the most time, or null when no stage was measured. */
    val slowest: Stage? get() = stages.filterValues { it > 0 }.maxByOrNull { it.value }?.key

    /** Time no stage accounts for (bookkeeping, the chat, the overlay), never negative. */
    val otherMs: Long get() = (totalMs - stages.filterKeys { it != Stage.TTS && it != Stage.ASR }.values.sum()).coerceAtLeast(0)

    /** One line of [SpeedLog]'s file: tab-separated `key=value`; the phrase last, without tabs or line breaks. */
    fun encode(): String = buildList {
        add("v=1")
        add("at=$at")
        add("kind=${route.code}")
        add("end=${end.code}")
        add("total=$totalMs")
        for ((s, ms) in stages) add("${s.code}=$ms")
        add("calls=$modelCalls")
        add("steps=$steps")
        ttftMs?.let { add("ttft=$it") }
        tokensIn?.let { add("tin=$it") }
        tokensOut?.let { add("tout=$it") }
        if (tokensEstimated) add("test=1")
        brain?.let { add("brain=${clean(it)}") }
        chargeUah?.let { add("uah=$it") }
        peakMb?.let { add("mb=$it") }
        if (voice) add("voice=1")
        phrase?.let { add("phrase=${clean(it)}") }
    }.joinToString("\t")

    companion object {
        /** At most this many characters of the task are kept, and only with «включать формулировку» on. */
        const val PHRASE_CHARS = 30

        /** The first [PHRASE_CHARS] characters of [task] on one line. */
        fun phraseOf(task: String): String = clean(task.trim()).take(PHRASE_CHARS)

        private fun clean(s: String): String = s.replace(Regex("[\\t\\r\\n]+"), " ")

        /** Reads a line of [encode]; null for a line that is not one (a newer format, a broken file). */
        fun decode(line: String): TaskProfile? {
            val map = HashMap<String, String>()
            for (part in line.split('\t')) {
                val i = part.indexOf('=')
                if (i > 0) map[part.substring(0, i)] = part.substring(i + 1)
            }
            if (map["v"] != "1") return null
            val at = map["at"]?.toLongOrNull() ?: return null
            val total = map["total"]?.toLongOrNull() ?: return null
            val stages = LinkedHashMap<Stage, Long>()
            for (s in Stage.entries) map[s.code]?.toLongOrNull()?.let { stages[s] = it }
            return TaskProfile(
                at = at,
                route = RouteKind.of(map["kind"].orEmpty()),
                end = TaskEnd.of(map["end"].orEmpty()),
                totalMs = total,
                stages = stages,
                modelCalls = map["calls"]?.toIntOrNull() ?: 0,
                steps = map["steps"]?.toIntOrNull() ?: 0,
                ttftMs = map["ttft"]?.toLongOrNull(),
                tokensIn = map["tin"]?.toIntOrNull(),
                tokensOut = map["tout"]?.toIntOrNull(),
                tokensEstimated = map["test"] == "1",
                brain = map["brain"],
                chargeUah = map["uah"]?.toLongOrNull(),
                peakMb = map["mb"]?.toLongOrNull(),
                voice = map["voice"] == "1",
                phrase = map["phrase"],
            )
        }
    }
}
