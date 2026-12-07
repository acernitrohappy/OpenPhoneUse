package com.phoneuse.agent

import com.phoneuse.i18n.tr

/**
 * GOLOS K54 (defect D8 from the phone): the limit on reading the screen without acting. The owner's real task «Открой
 * настройки и найди сведения о телефоне» began on GOLOS's own chat; the local model called get_screen dozens of times,
 * never acted, and the run ended only at the step limit. Neither K24's [RepeatGuard] (a read never fails) nor K35's
 * [GoalGuard.Circling] (reads are not evidence) counts such calls.
 *
 * Here a look is get_screen, screenshot or wait ([OBSERVING]). Looks in a row on a screen that did not change (its
 * fingerprint, digits aside, see [ScreenJournal.fingerprint]) are counted; any other tool the executor runs (an action,
 * a data tool) starts the count again, and so does a look that finds a new screen (it counts as the first look at it).
 * From the [hintAt]-th look the result carries [HINT]; at the [stopAt]-th the run stops ([Verdict.STOP]). The plan and
 * more_tools ([NEUTRAL]) neither count nor reset. The same for every brain: only what the model is told differs.
 * Pure, no Android.
 */
class ObserveGuard(
    private val hintAt: Int = HINT_AT,
    private val stopAt: Int = STOP_AT,
) {
    enum class Verdict { GO, HINT, STOP }

    /** Looks in a row at the same screen. */
    var count = 0
        private set

    private var last: Int? = null

    /** Records [tool]'s call; [screen] is the fingerprint of the screen its result carries, or null when it has none. */
    fun record(tool: String, screen: Int?): Verdict {
        if (tool in NEUTRAL) return Verdict.GO
        if (tool !in OBSERVING) {
            count = 0
            last = null
            return Verdict.GO
        }
        val changed = screen != null && last != null && screen != last
        count = if (changed) 1 else count + 1
        if (screen != null) last = screen
        return when {
            count >= stopAt -> Verdict.STOP
            count >= hintAt -> Verdict.HINT
            else -> Verdict.GO
        }
    }

    companion object {
        /** The look in a row from which the result carries [HINT]. */
        const val HINT_AT = 3

        /** The look in a row that stops the run. */
        const val STOP_AT = 6

        /** Tools that only look at the screen. */
        val OBSERVING: Set<String> = setOf("get_screen", "screenshot", "wait")

        /** Tools that neither act nor look: they leave the count as it is. */
        val NEUTRAL: Set<String> = setOf("update_plan", "more_tools")

        /** Added to a look's result from the [HINT_AT]-th one (the tool protocol is English, like every other result). */
        const val HINT =
            "NOTE: the screen has not changed. Do not read the screen again: do an action (open_app, tap, scroll, " +
                "press_key, …) or call finish."

        /** The user's line when the run stopped; [anythingDone]: an action went through before (then PARTIAL). */
        fun stopNote(anythingDone: Boolean): String =
            if (anythingDone) {
                tr(
                    "The model kept reading the screen and did not act, so I stopped. The task is not finished.",
                    "모델이 화면만 계속 읽고 동작하지 않아서 멈췄어요. 작업을 끝내지 못했어요.",
                )
            } else {
                tr(
                    "The model kept reading the screen and did not act, so I stopped. Nothing was done.",
                    "모델이 화면만 계속 읽고 동작하지 않아서 멈췄어요. 아무것도 하지 않았어요.",
                )
            }
    }
}
