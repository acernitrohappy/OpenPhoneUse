package com.phoneuse.agent.skills

import com.phoneuse.screen.CompressedScreen

/**
 * GOLOS K67: what the code reads off a screen by itself, from the accessibility tree, without the model: the first
 * places of a map's results with their distances ([places]), and the text of a document shown on the screen ([document],
 * cut into parts for the voice by [parts]). Pure: run in the JVM tests on fixtures.
 */
object ScreenText {
    /** A place of a map's list: its [name] and its [distance] as the app wrote it («350 м», «1,2 км»). */
    data class Place(val name: String, val distance: String)

    /** A distance as map apps write it: «350 м», «1,2 км», «0.4 mi», «800 ft». */
    private val DISTANCE = Regex("(?<![\\p{L}\\p{N}.,])(\\d+(?:[.,]\\d+)?)\\s?(км|м|km|m|mi|ft|миль|мили|милях)(?![\\p{L}])", RegexOption.IGNORE_CASE)

    /** A rating, a count of reviews, a price level: not a name. */
    private val NOT_NAME = Regex("^[\\d\\s.,()★☆·•+\\-–—/%:\$₽€]*$")

    /** A place's state or the list's chrome, never its name. */
    private val CHROME = setOf(
        "открыто", "закрыто", "открыто круглосуточно", "скоро закроется", "скоро откроется", "open", "closed", "open 24 hours",
        "closes soon", "opens soon", "маршрут", "directions", "позвонить", "call", "сайт", "website", "сохранить", "save",
        "поделиться", "share", "результаты", "results", "список", "list", "карта", "map", "фильтры", "filters", "рейтинг",
        "rating", "открыто сейчас", "open now", "реклама", "ad", "sponsored", "спонсор",
    )

    private val SEPARATORS = Regex("\\s*[·•|]\\s*|\\s*,\\s+")

    /**
     * The first [max] places on [screen] that show a distance, in the screen's order. A place's name is the first
     * line of its own label when that label holds the whole place («Ригла, 4,5 звезды, Аптека, 350 м»); else the
     * nearest name-like label above the distance since the previous place (not a rating, a state, a category line with
     * separators, nor the [query] in the search box). Nothing read: empty (the caller says so honestly).
     */
    fun places(screen: CompressedScreen, query: String = "", max: Int = 3): List<Place> {
        val rows = screen.elements.entries
            .filter { (_, n) -> !n.editable && !n.password && n.visibleToUser && !n.covered }
            .sortedWith(compareBy({ it.value.bounds.top }, { it.value.bounds.left }))
            .mapNotNull { (i, n) -> (screen.fullLabels[i] ?: n.text ?: n.contentDescription)?.trim()?.takeIf { it.isNotEmpty() } }
        val out = ArrayList<Place>()
        var since = 0
        val q = SkillMatch.norm(query)
        for ((k, label) in rows.withIndex()) {
            val m = DISTANCE.find(label) ?: continue
            val distance = m.value.trim()
            val segments = label.split(SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }
            val own = segments.firstOrNull()?.takeIf { segments.size >= 3 && nameLike(it, q) && DISTANCE.find(it) == null }
            val above = (k - 1 downTo since).asSequence().map { rows[it] }.firstOrNull { nameLike(it, q) && !SEPARATORS.containsMatchIn(it) && DISTANCE.find(it) == null }
            val name = own ?: above ?: segments.firstOrNull()?.takeIf { nameLike(it, q) && DISTANCE.find(it) == null }
            since = k + 1
            if (name == null || out.any { it.name == name }) continue
            out += Place(name.take(MAX_NAME), distance)
            if (out.size >= max) break
        }
        return out
    }

    private fun nameLike(s: String, query: String): Boolean {
        val t = s.trim()
        if (t.length < 2 || !t.any { it.isLetter() } || NOT_NAME.matches(t)) return false
        val n = SkillMatch.norm(t)
        if (n in CHROME || n == query || n.startsWith("открыто до") || n.startsWith("закрыто до") || n.startsWith("open until") || n.startsWith("closes ")) return false
        return true
    }

    /**
     * The document's text on [screen]: the labels of its text lines in reading order (top to bottom), without the
     * buttons' own names (an element known only by its description), text fields, and words repeated by the toolbar.
     * Empty when the screen shows no text of a document (a scan, a picture, a screen the app hides).
     */
    fun document(screen: CompressedScreen): String {
        val lines = screen.elements.values
            .filter { n -> !n.editable && !n.password && n.visibleToUser && !n.covered && !n.text.isNullOrBlank() }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            .mapNotNull { n -> n.text?.trim()?.takeIf { it.length >= MIN_LINE || it.any(Char::isDigit) } }
        val seen = HashSet<String>()
        val kept = lines.filter { seen.add(it) }
        val text = kept.joinToString("\n")
        // A few words (a toolbar, a title) are not a document.
        return if (text.count { it.isLetter() } < MIN_LETTERS) "" else text
    }

    /** [text] cut into parts of at most [size] characters, at the end of a sentence (or a line, or a word) where it can. */
    fun parts(text: String, size: Int = PART): List<String> {
        val out = ArrayList<String>()
        var rest = text.trim()
        while (rest.isNotEmpty()) {
            if (rest.length <= size) {
                out += rest
                break
            }
            val window = rest.substring(0, size)
            val cut = listOf(window.lastIndexOf(". "), window.lastIndexOf("! "), window.lastIndexOf("? "), window.lastIndexOf('\n'))
                .maxOrNull()?.takeIf { it >= size / 3 }?.plus(1)
                ?: window.lastIndexOf(' ').takeIf { it >= size / 3 }
                ?: size
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        return out.filter { it.isNotEmpty() }
    }

    const val PART = 600
    private const val MAX_NAME = 60
    private const val MIN_LINE = 3
    private const val MIN_LETTERS = 60
}
