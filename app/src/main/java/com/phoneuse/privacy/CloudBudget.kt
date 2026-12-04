package com.phoneuse.privacy

import com.phoneuse.i18n.tr
import java.time.LocalDate

/**
 * GOLOS K42: the owner's limit on cloud use (Settings › Cloud): tasks a day and a month ([DAY_DEFAULT] / [MONTH_DEFAULT])
 * and the tokens the providers reported. Every task that went to a cloud model counts; once a limit is reached the
 * hybrid brain offers the cloud no more until the next day or month. The counts live in the settings, on the phone.
 */
object CloudBudget {
    const val DAY_DEFAULT = 20
    const val MONTH_DEFAULT = 200

    /** What Settings › Cloud offers for each limit. */
    val DAY_OPTIONS = listOf(5, 10, 20, 50, 100)
    val MONTH_OPTIONS = listOf(50, 100, 200, 500, 1000)

    /** Tasks counted on [day] (LocalDate.toEpochDay) and in [month] ([monthOf]), and tokens reported in [month]. */
    data class Usage(val day: Long = 0, val dayTasks: Int = 0, val month: Int = 0, val monthTasks: Int = 0, val monthTokens: Long = 0) {
        /** The counts as they stand on [today]: a new day or month starts from zero. */
        fun on(today: LocalDate): Usage {
            val d = today.toEpochDay()
            val m = monthOf(today)
            return Usage(d, if (day == d) dayTasks else 0, m, if (month == m) monthTasks else 0, if (month == m) monthTokens else 0)
        }

        /** One more cloud task on [today]. */
        fun plusTask(today: LocalDate): Usage = on(today).let { it.copy(dayTasks = it.dayTasks + 1, monthTasks = it.monthTasks + 1) }

        /** [tokens] more reported by the provider on [today] (none reported: nothing changes). */
        fun plusTokens(today: LocalDate, tokens: Long): Usage = on(today).let { it.copy(monthTokens = it.monthTokens + tokens.coerceAtLeast(0)) }
    }

    fun monthOf(date: LocalDate): Int = date.year * 12 + date.monthValue - 1

    enum class State { OK, DAY, MONTH }

    /** Whether one more task may go to the cloud on [today]. */
    fun state(usage: Usage, today: LocalDate, dayLimit: Int, monthLimit: Int): State {
        val u = usage.on(today)
        return when {
            u.monthTasks >= monthLimit -> State.MONTH
            u.dayTasks >= dayLimit -> State.DAY
            else -> State.OK
        }
    }

    /** The line on the result when the limit stopped the offer. */
    fun reached(state: State): String? = when (state) {
        State.OK -> null
        State.DAY -> tr("The cloud limit for today is used up.", "오늘의 클라우드 한도를 다 썼어요.")
        State.MONTH -> tr("The cloud limit for this month is used up.", "이번 달 클라우드 한도를 다 썼어요.")
    }

    /** Settings › Cloud: "Today 3 of 20 · this month 41 of 200 · 120 000 tokens". */
    fun summary(usage: Usage, today: LocalDate, dayLimit: Int, monthLimit: Int): String {
        val u = usage.on(today)
        val tokens = if (u.monthTokens > 0) tr(" · tokens: ${u.monthTokens}", " · 토큰: ${u.monthTokens}") else ""
        return tr("Today ${u.dayTasks} of $dayLimit · this month ${u.monthTasks} of $monthLimit", "오늘 ${u.dayTasks}/$dayLimit · 이번 달 ${u.monthTasks}/$monthLimit") + tokens
    }

    val DAY_TITLE: String get() = tr("Cloud tasks a day, at most", "하루 클라우드 작업 한도")
    val MONTH_TITLE: String get() = tr("Cloud tasks a month, at most", "한 달 클라우드 작업 한도")
    val USED_TITLE: String get() = tr("Cloud used", "클라우드 사용량")

    /** The next option after [current] in [options] (round). */
    fun next(options: List<Int>, current: Int): Int = options.firstOrNull { it > current } ?: options.first()
}
