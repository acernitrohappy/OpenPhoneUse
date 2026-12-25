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

    /** GOLOS K39: while nothing can start (the cloud is chosen but not allowed): the banner above says what to do. */
    val MIC_NOT_READY_HINT: String get() = tr("First do what the message above says", "먼저 위의 안내대로 해 주세요")

    /**
     * The line under the mic's heading: the examples, which are simple commands and work without a neural network
     * (GOLOS K92, UX-05), or while [nothingWorks] what to do first. The heading itself stays [MIC] (the screen's tests and
     * the e2e flows find the home screen by it).
     */
    fun micHint(nothingWorks: Boolean): String = if (nothingWorks) MIC_NOT_READY_HINT else MIC_HINT

    /** The mic's name for TalkBack; it never says that tasks cannot be done. */
    fun micName(nothingWorks: Boolean): String = if (nothingWorks) "$MIC. $MIC_NOT_READY_HINT" else MIC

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

    /**
     * K99: whether the running task's panel shows. [live]: its answer is still being made; [wasLive]: it was, in this
     * run. After the answer is stored the run still tidies up for a moment: the panel must not say "Working…" under it.
     */
    fun showStatus(runningHere: Boolean, live: Boolean, wasLive: Boolean): Boolean = runningHere && (live || !wasLive)

    /** One line of at most [max] characters, ending in "…" when cut. */
    fun shorten(text: String, max: Int = 90): String {
        val one = text.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= max) one else one.take(max - 1).trimEnd() + "…"
    }
}
