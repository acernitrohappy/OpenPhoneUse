package com.phoneuse.ui.home

import com.phoneuse.chat.StepLog
import com.phoneuse.i18n.tr

/**
 * GOLOS K36: the words of GOLOS's own home screen and of a running task's status. Plain functions, so the JVM tests
 * check them (and what TalkBack reads) without a screen.
 */
object HomeText {
    /** The big mic's label and its name for TalkBack. */
    val MIC: String get() = tr("Say what to do", "무엇을 할지 말해 주세요")

    /** The mic's name for TalkBack while it listens. */
    val MIC_LISTENING: String get() = tr("Listening. Tap to finish", "듣고 있어요. 다 말했으면 누르세요")

    /** Under the mic: what to say, in the owner's own kind of words. */
    val MIC_HINT: String get() = tr("For example: “Open settings” or “Set an alarm for 7”", "예: “설정 열어줘”, “7시에 알람 맞춰줘”")

    /** GOLOS K39: while the brain is not ready the mic promises nothing: no examples under it, but this. */
    val MIC_NOT_READY: String get() = tr("Lucirion Voice cannot do tasks yet", "Lucirion Voice는 아직 작업을 할 수 없어요")

    /** GOLOS K39: after it: the banner above says why and what to do. */
    val MIC_NOT_READY_HINT: String get() = tr("First do what the message above says", "먼저 위의 안내대로 해 주세요")

    /**
     * GOLOS K39: the line under the mic's heading: the examples, or while [notReady] that tasks cannot be done yet.
     * The heading itself stays [MIC] (the screen's tests and the e2e flows find the home screen by it).
     */
    fun micHint(notReady: Boolean): String = if (notReady) "$MIC_NOT_READY. $MIC_NOT_READY_HINT" else MIC_HINT

    /** GOLOS K39: the mic's name for TalkBack: [MIC], and while [notReady] that tasks cannot be done yet. */
    fun micName(notReady: Boolean): String = if (notReady) "$MIC. $MIC_NOT_READY" else MIC

    val RECENT: String get() = tr("Recent tasks", "최근 작업")
    val NO_RECENT: String get() = tr("No tasks yet. Press the mic and say what to do.", "아직 작업이 없어요. 마이크를 누르고 할 일을 말해 주세요.")
    val TODAY: String get() = tr("Today", "오늘 챙길 것")

    /** The setup reminder on the home screen while the wizard was skipped and something important is missing. */
    val SETUP_LEFT: String get() = tr("Finish setting up Lucirion Voice", "Lucirion Voice 설정 마치기")

    val STOP: String get() = tr("Stop", "중단")
    val STOP_LABEL: String get() = tr("Stop the task", "작업 중단")

    /** The recent task row's name for TalkBack: "Task: <title>, <when>. Open". */
    fun recentLabel(title: String, whenText: String): String {
        val name = title.ifBlank { tr("New chat", "새 대화") }
        return tr("Task: $name, $whenText. Open", "작업: $name, $whenText. 열기")
    }

    /**
     * The status line of a running task: "Step 3: Opening Settings", or "Working…" before the first step. What a
     * step says comes from the agent (StepLog.text), shortened to one line.
     */
    fun status(steps: List<StepLog>, asking: Boolean): String {
        if (asking) return tr("Waiting for your answer", "답을 기다리고 있어요")
        val last = steps.lastOrNull()?.text?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        if (last.isEmpty()) return tr("Working…", "작업 중…")
        val n = steps.size
        val what = shorten(last)
        return tr("Step $n: $what", "${n}단계: $what")
    }

    /** One line of at most [max] characters, ending in "…" when cut. */
    fun shorten(text: String, max: Int = 90): String {
        val one = text.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= max) one else one.take(max - 1).trimEnd() + "…"
    }
}
