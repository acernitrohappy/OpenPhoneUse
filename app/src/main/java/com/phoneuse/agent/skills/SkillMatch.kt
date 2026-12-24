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

    // ---- K90 (E1): a search's results ----------------------------------------------------------------------------------

    /** «Нет результатов по запросу «…»», «Ничего не найдено»: words about the search, not a result of it. */
    private val NOTHING_FOUND = Regex(
        "^(?:к сожалению |извините |sorry )?(?:(?:по|на) (?:вашему )?запрос[уа]? .{0,80}?)?(?:ничего не (?:найдено|нашлось|нашли)|нет (?:результатов|совпадений)|" +
            "(?:результатов|совпадений) (?:нет|не найдено)|(?:результаты|совпадения) не найдены|не найдено|не удалось найти|мы не нашли|0 результатов|" +
            "no (?:results|matches|matching|items found)|nothing (?:was )?found|0 results|(?:we )?(?:couldn t|could not|can t) find|검색 결과(?:가)? ?없|결과 없음)",
    )

    /** «Искать «…» в интернете»: an offer to search on. */
    private val SEARCH_ON = Regex("^(?:искать|найти|поиск|поискать|search|find)(?: for| в| на| по)? ")

    fun nothingFound(label: String): Boolean = label.length <= 200 && NOTHING_FOUND.containsMatchIn(norm(label))

    /** The best result row for [s]: under the search field (when one is there), never a message about the search. */
    fun result(screen: CompressedScreen, s: Selector): Int? {
        val rows = candidates(screen, s).filter { i ->
            val label = screen.fullLabels[i].orEmpty()
            val l = norm(label)
            val wanted = (s.any + s.text + s.desc).any { norm(it) == l }
            !nothingFound(label) && (wanted || !SEARCH_ON.containsMatchIn(l))
        }
        val field = screen.elements.values.filter { it.editable && !it.covered }.minOfOrNull { it.bounds.bottom }
        return rows.firstOrNull { field == null || screen.elements.getValue(it).bounds.top >= field } ?: rows.firstOrNull()
    }

    // ---- K90: a recorded path ------------------------------------------------------------------------------------------

    /**
     * The element of [screen] a recorded step means, or null: the one with exactly its label (but for a counter, a time
     * or a tail that changes by itself, [PathLabel]), else the one with its view id where nothing else has that id. Two
     * different labels that differ only in what is left out («Группа (1)», «Группа (2)») are not told apart: null.
     */
    fun exact(screen: CompressedScreen, s: Selector): Int? {
        if (s.empty) return find(screen, s)
        class Hit(val index: Int, val same: PathLabel.Same, val shown: String, val tappable: Boolean, val top: Int)
        val hits = shown(screen, s.role).mapNotNull { (i, n) ->
            if (n.viewId != null && s.id.any { sameId(it, n.viewId) }) {
                return@mapNotNull Hit(i, PathLabel.Same.EXACT, "", n.clickable || n.editable, n.bounds.top)
            }
            val (same, label) = pairs(screen, i, n, s).map { (w, l) -> PathLabel.same(w, l, s.tail || PathLabel.hasTail(w)) to l }.maxByOrNull { it.first.ordinal } ?: return@mapNotNull null
            if (same == PathLabel.Same.NO) null else Hit(i, same, norm(label), n.clickable || n.editable, n.bounds.top)
        }
        if (hits.isNotEmpty()) {
            val group = hits.filter { it.tappable }.ifEmpty { hits }
            val best = group.maxOf { it.same.ordinal }
            val top = group.filter { it.same.ordinal == best }
            if (best == PathLabel.Same.STABLE.ordinal && top.map { it.shown }.distinct().size > 1) return null
            return top.minByOrNull { it.top }?.index
        }
        val spare = s.spareId ?: return null
        val same = shown(screen, s.role).filter { (_, n) -> n.viewId.equals(spare, ignoreCase = true) }
        val (i, n) = same.singleOrNull() ?: return null
        // The same role: a button for a button, a field for a field; and never one that says the opposite.
        if (n.editable != (s.role == Selector.Role.FIELD)) return null
        val recorded = s.text + s.desc + s.any
        if (PathLabel.names(screen, i, n).any { l -> recorded.any { PathLabel.opposite(it, l) } }) return null
        return i
    }

    /** An element close to a recorded step's label but not it: only for a question to the owner, never touched by itself. */
    class Close(val index: Int, val label: String)

    fun close(screen: CompressedScreen, s: Selector): Close? {
        if (s.empty) return null
        return shown(screen, s.role).mapNotNull { (i, n) ->
            val names = pairs(screen, i, n, s)
            if (names.any { (w, l) -> PathLabel.opposite(w, l) }) return@mapNotNull null
            val best = names.map { (w, l) ->
                val score = when {
                    PathLabel.same(w, l) != PathLabel.Same.NO || PathLabel.sameButNumbers(w, l) -> 80
                    else -> words(w, listOf(l))
                }
                l to score
            }.maxByOrNull { it.second } ?: return@mapNotNull null
            if (best.second <= 0) null else Triple(Close(i, best.first), best.second + if (n.clickable || n.editable) 5 else 0, n.bounds.top)
        }.sortedWith(compareByDescending<Triple<Close, Int, Int>> { it.second }.thenBy { it.third }).firstOrNull()?.first
    }

    /** Whether the element [i] still goes by [label] (what the owner said yes to). */
    fun named(screen: CompressedScreen, label: String, role: Selector.Role): Int? =
        shown(screen, role).firstOrNull { (i, n) -> PathLabel.names(screen, i, n).any { norm(it) == norm(label) } }?.first

    private fun shown(screen: CompressedScreen, role: Selector.Role): List<Pair<Int, UiNode>> =
        screen.elements.entries.filter { (_, n) -> !n.covered && n.visibleToUser && roleFits(role, n) }.map { it.key to it.value }

    /** The recorded words of [s] against the names of the element they may be. */
    private fun pairs(screen: CompressedScreen, i: Int, n: UiNode, s: Selector): List<Pair<String, String>> {
        val names = PathLabel.names(screen, i, n)
        return (s.text + s.desc + s.any).distinct().flatMap { w -> names.map { w to it } }
    }

    private fun sameId(recorded: String, shown: String): Boolean =
        shown.equals(recorded, ignoreCase = true) || shown.substringAfterLast('/').equals(recorded.substringAfterLast('/'), ignoreCase = true)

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

    private val NOT_BEFORE = listOf("не", "not", "don t")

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
                    // K90: «Не войти» is the opposite of «Войти», for a plan too.
                    NOT_BEFORE.any { " $it $w " in " $l " } -> 0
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
