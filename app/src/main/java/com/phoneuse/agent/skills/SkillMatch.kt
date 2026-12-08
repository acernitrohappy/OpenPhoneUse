package com.phoneuse.agent.skills

import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode

/**
 * GOLOS K59: finds a [Selector]'s element on a screen as the model would read it: by the element's text, label,
 * description, hint and view id, never by a point. The best match wins: the whole label is one of the words, then a
 * label that starts with one, then one that holds it as a word, then (for words of 4 letters and more) as a part.
 * Ties go to a tappable element, then to the one higher on the screen (the first search result, the toolbar).
 */
object SkillMatch {
    /** Words in a search button's or field's names (and in view ids), as the messenger guard knows them. */
    val SEARCH_WORDS = listOf("поиск", "search", "искать", "найти", "검색")

    fun norm(s: String): String = s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** The index of [selector]'s element on [screen], or null. */
    fun find(screen: CompressedScreen, selector: Selector): Int? = candidates(screen, selector).firstOrNull()

    /** Every element of [screen] that [selector] matches, best first. */
    fun candidates(screen: CompressedScreen, selector: Selector): List<Int> {
        val scored = screen.elements.mapNotNull { (i, n) ->
            if (n.covered || !n.visibleToUser || !roleFits(selector.role, n)) return@mapNotNull null
            val s = score(screen, i, n, selector)
            if (s <= 0) null else Triple(i, s + if (n.clickable || n.editable) 5 else 0, n.bounds.top)
        }
        return scored.sortedWith(compareByDescending<Triple<Int, Int, Int>> { it.second }.thenBy { it.third }).map { it.first }
    }

    private fun roleFits(role: Selector.Role, n: UiNode): Boolean = when (role) {
        Selector.Role.ANY -> true
        Selector.Role.FIELD -> n.editable && !n.password
        Selector.Role.BUTTON -> !n.editable && (n.clickable || n.contentDescription != null)
        Selector.Role.ROW -> !n.editable
    }

    private fun score(screen: CompressedScreen, i: Int, n: UiNode, s: Selector): Int {
        if (s.empty) {
            // A bare role: a field prefers a search field, then the focused one; anything else matches as is.
            if (s.role != Selector.Role.FIELD) return 1
            val names = listOfNotNull(n.hint, n.contentDescription, n.viewId?.substringAfterLast('/'), screen.fullLabels[i]).map(::norm)
            return when {
                names.any { name -> SEARCH_WORDS.any { it in name } } -> 3
                n.focused -> 2
                else -> 1
            }
        }
        val texts = listOfNotNull(screen.fullLabels[i], n.text)
        val descs = listOfNotNull(n.contentDescription)
        val all = texts + descs + listOfNotNull(n.hint)
        var best = 0
        for (w in s.text) best = maxOf(best, words(w, texts))
        for (w in s.desc) best = maxOf(best, words(w, descs))
        for (w in s.any) best = maxOf(best, words(w, all))
        val id = n.viewId
        if (id != null) {
            val tail = id.substringAfterLast('/').lowercase()
            for (w in s.id) {
                val want = w.lowercase()
                best = maxOf(
                    best,
                    when {
                        id.equals(w, ignoreCase = true) || tail == want.substringAfterLast('/') -> 90
                        want.length >= 4 && want in tail -> 30
                        else -> 0
                    },
                )
            }
        }
        return best
    }

    /** How well [word] names one of [labels] (0: not at all). */
    fun words(word: String, labels: List<String>): Int {
        val w = norm(word)
        if (w.isEmpty()) return 0
        var best = 0
        for (raw in labels) {
            val l = norm(raw)
            if (l.isEmpty()) continue
            best = maxOf(
                best,
                when {
                    l == w -> 100
                    l.startsWith("$w ") -> 60
                    " $w " in " $l " -> 40
                    w.length >= 4 && w in l -> 20
                    else -> 0
                },
            )
        }
        return best
    }

    /**
     * K67: whether the field [i] reads as a search field: its hint, description, id or label holds a search word
     * («Поиск», «Search», «Искать»); a message field («Сообщение», «Message») never does.
     */
    fun searchy(screen: CompressedScreen, i: Int, n: UiNode): Boolean =
        listOfNotNull(n.hint, n.contentDescription, n.viewId?.substringAfterLast('/'), screen.fullLabels[i])
            .map(::norm).any { name -> SEARCH_WORDS.any { it in name } }

    /**
     * K67: whether the executor takes Enter in [n] as a search's, with no send card: the same marks it reads
     * (ToolExecutor.isSearchField: "search", "query", "검색", "찾기" in the description, hint, view id or class). A field
     * that reads as a search only in Russian («Поиск» with an id like "fsz") would ask «Ввести и отправить» there; the
     * skill sends such a query by its suggestion or the search button instead (SkillEngine), never by weakening the card.
     */
    fun quietSubmit(n: UiNode): Boolean {
        val hay = listOfNotNull(n.contentDescription, n.hint, n.viewId, n.className).joinToString(" ").lowercase()
        return QUIET_SUBMIT.any { it in hay }
    }

    private val QUIET_SUBMIT = listOf("검색", "찾기", "search", "query")

    /** Whether [expect] holds on [screen]; null when it does, else what is missing (for the user and the model). */
    fun miss(screen: CompressedScreen?, expect: Expect): String? {
        if (screen == null) return "no screen"
        if (expect.app.isNotEmpty()) {
            val pkg = screen.packageName?.lowercase().orEmpty()
            if (expect.app.none { a -> a.lowercase().let { it == pkg || (it.length >= 4 && it in pkg) } }) return "app ${expect.app.first()} not in front"
        }
        expect.has?.let { if (find(screen, it) == null) return "«${it.shown}» not on the screen" }
        expect.gone?.let { if (find(screen, it) != null) return "«${it.shown}» still on the screen" }
        return null
    }
}
