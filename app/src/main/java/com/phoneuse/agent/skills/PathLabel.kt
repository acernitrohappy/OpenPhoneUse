package com.phoneuse.agent.skills

import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode

/**
 * GOLOS K90: a button's label in a recorded path («Память путей»). A path is repeated without anyone looking, so its
 * step touches only the very label that was shown: «Иван» is never «Иван Петрович директор», and «Войти» is never «Не
 * войти». What changes by itself (a counter, a time, a chat's last message) is not part of the label ([stable]). Pure.
 */
internal object PathLabel {
    /** Labels longer than this are cut to their first part. */
    private const val MAX = 60

    /** «(2)», «[99+]» at the end. */
    private val COUNTER = Regex("\\s*[(\\[]\\s*\\d[\\d\\s.,]*\\+?\\s*[)\\]]\\s*$")
    private val PARTS = Regex("\\s*[,;·•|]\\s+|\\s*\\n\\s*")
    private val O = setOf(RegexOption.IGNORE_CASE)

    /** A part of a label that changes by itself: a time, a day, «5 непрочитанных», «2 товара». */
    private val VOLATILE = listOf(
        Regex("^(?:в\\s+|at\\s+)?\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\s*[ap]\\.?m\\.?)?$", O),
        Regex("^(?:сегодня|вчера|позавчера|today|yesterday|только что|just now|пн|вт|ср|чт|пт|сб|вс|mon|tue|wed|thu|fri|sat|sun)\\.?$", O),
        Regex("^\\d{1,2}\\s+(?:янв|фев|мар|апр|мая|май|июн|июл|авг|сен|окт|ноя|дек|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\p{L}*\\.?(?:\\s+\\d{4})?$", O),
        Regex("^\\d{1,2}[./]\\d{1,2}(?:[./]\\d{2,4})?$"),
        Regex(
            "^\\d+\\+?\\s+(?:нов|непрочит|сообщен|уведомлен|товар|позици|пропущен|unread|new|message|notification|item|missed)\\p{L}*(?:\\s+\\p{L}+){0,2}$", O,
        ),
        Regex("^(?:нет\\s+новых|no\\s+new)(?:\\s+\\p{L}+)?$", O),
    )

    private val NOT = setOf("не", "ни", "нет", "без", "никогда", "нельзя", "невозможно", "отмена", "отменить", "отмени", "отказаться", "not", "don", "no", "never", "cancel", "without", "취소")

    /** A key of a PIN pad: «5», «2 ABC», «Цифра 5». */
    private val PIN_KEY = Regex("^\\d(?:\\s*[\\p{Lu}]{2,5})?$")
    private val PIN_KEY_NAMED = Regex("^(?:цифра|кнопка|клавиша|digit|number|key|button)\\s*\\d$", O)
    private val PIN_KEY_ID = Regex("(?:digit|num|number|key|keypad|pin|passcode|btn|button)[a-z_]*_?\\d$", O)

    private fun clean(s: String): String = s.replace(Regex("[ \\t\\u00A0]+"), " ").trim()

    /** [raw] without its counter, time and tail: «Корзина (2)» → «Корзина», «Мама, привет, 12:30» → «Мама». */
    fun stable(raw: String): String {
        val whole = clean(raw)
        var t = whole
        val parts = whole.split(PARTS).map { it.trim() }.filter { it.isNotEmpty() }
        // A tail goes only when something in it changes by itself; «Иван, директор» stays whole.
        if (parts.size > 1 && parts.any(::changes)) t = parts.firstOrNull { !changes(it) } ?: whole
        t = COUNTER.replace(t, "").trim().ifEmpty { whole }
        t = t.replace(Regex("\\s+"), " ")
        if (t.length <= MAX) return t
        val head = t.substringBefore(", ").trim()
        return (if (head.length in 2..MAX) head else t.take(MAX)).trim()
    }

    private fun changes(part: String): Boolean = VOLATILE.any { it.matches(part) }

    enum class Same { NO, STABLE, EXACT }

    /** Whether [shown] on the screen is the label [recorded]: whole, or but for what changes by itself. */
    fun same(recorded: String, shown: String): Same {
        val a = SkillMatch.norm(recorded)
        val b = SkillMatch.norm(shown)
        if (a.isEmpty() || b.isEmpty()) return if (recorded.isNotBlank() && recorded.trim() == shown.trim()) Same.EXACT else Same.NO
        if (a == b) return Same.EXACT
        return if (SkillMatch.norm(stable(recorded)) == SkillMatch.norm(stable(shown))) Same.STABLE else Same.NO
    }

    /** One of the two says no and the other does not: never the same button, not even with a question. */
    fun opposite(a: String, b: String): Boolean = says(a) != says(b)

    private fun says(s: String): Boolean = SkillMatch.norm(s).split(' ').any { it in NOT }

    /** The same words but for the numbers («Входящие 12» and «Входящие 15»): close enough to ask about. */
    fun sameButNumbers(a: String, b: String): Boolean {
        fun words(s: String) = SkillMatch.norm(s).split(' ').filter { w -> w.any { it.isLetter() } }
        return words(a).let { it.isNotEmpty() && it == words(b) }
    }

    /** Whether [label] is one digit of a PIN pad. Never recorded, whatever the screen says about itself. */
    fun pinKey(label: String?): Boolean {
        val t = label?.let(::clean) ?: return false
        return PIN_KEY.matches(t) || PIN_KEY_NAMED.matches(t)
    }

    /** The same by the view id of a key without words («digit_5»). */
    fun pinKeyId(viewId: String?): Boolean = viewId != null && PIN_KEY_ID.containsMatchIn(viewId.substringAfterLast('/'))

    /** The first words inside [n] (a row's title), as its touch event names it; null when there are none. */
    fun title(n: UiNode): String? {
        for (c in n.children) {
            if (c.editable || c.password || c.isActionable) continue
            val own = (c.text?.takeIf { it.isNotBlank() } ?: c.contentDescription?.takeIf { it.isNotBlank() })
            (own ?: title(c))?.let { return it }
        }
        return null
    }

    /** Every name the element [i] of [screen] goes by. */
    fun names(screen: CompressedScreen, i: Int, n: UiNode): List<String> =
        listOfNotNull(n.text, title(n).takeIf { n.text.isNullOrBlank() }, n.contentDescription, screen.fullLabels[i], n.hint.takeIf { n.editable })
            .filter { it.isNotBlank() }.distinct()
}
