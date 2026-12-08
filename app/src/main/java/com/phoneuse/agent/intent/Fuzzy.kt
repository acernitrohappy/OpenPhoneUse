package com.phoneuse.agent.intent

/**
 * GOLOS K71: the closeness of words and of a phrase to an example with slots ([Template]), without a model. Pure, fast
 * (a phrase is a dozen words, a template a few elements): the phone spends well under a millisecond per template.
 */
object Fuzzy {
    /**
     * Levenshtein distance between [a] and [b] (insertions, deletions, substitutions, each 1), with two neighbouring
     * letters swapped also counting 1 («инстаргам» for «инстаграм»: the optimal string alignment distance).
     */
    fun distance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev2 = IntArray(b.length + 1)
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var d = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d = minOf(d, prev2[j - 2] + 1)
                cur[j] = d
            }
            val t = prev2
            prev2 = prev
            prev = cur
            cur = t
        }
        return prev[b.length]
    }

    /**
     * 1.0 for the same word, down to 0.0: one minus the distance over the longer length. Words whose lengths differ by
     * more than a fifth are not compared letter by letter (0.0 at once: they are never close enough).
     */
    fun similarity(a: String, b: String): Double {
        val n = maxOf(a.length, b.length)
        if (n == 0) return 1.0
        if (kotlin.math.abs(a.length - b.length) * 5 > n) return 0.0
        return 1.0 - distance(a, b).toDouble() / n
    }

    /** Endings of Russian words, longest first: a simple stemmer (the stem keeps at least 3 letters). */
    private val ENDINGS = listOf(
        "иями", "ями", "ами", "ите", "ешь", "ете", "ишь", "ого", "его", "ому", "ему", "ыми", "ими", "ться", "тся",
        "ая", "яя", "ое", "ее", "ые", "ие", "ый", "ий", "ой", "ую", "юю", "ом", "ем", "ам", "ям", "ах", "ях", "ов", "ев",
        "ть", "ти", "ет", "ит", "ут", "ют", "ат", "ят",
        "а", "я", "у", "ю", "е", "ы", "и", "о", "ь", "й",
    )

    /**
     * [w] without its ending: «найдите» → «найд», «будильника» → «будильник», «минуты» → «минут». A past tense («включил»,
     * «нашла») keeps its «л»: a statement is never read as a command.
     */
    fun stem(w: String): String {
        if (w.length <= 3 || w.first() !in 'а'..'я') return w
        for (e in ENDINGS) if (w.endsWith(e) && w.length - e.length >= 3) return w.dropLast(e.length)
        return w
    }

    /**
     * How well the phrase word [w] is the template word [alt]: 1.0 the same, 0.97 the same stem (another form of the
     * word), down to 0.8 by letters for words of 5 letters and more (a slip of recognition), else 0.
     */
    fun word(w: String, alt: String, wStem: String = stem(w), altStem: String = stem(alt)): Double {
        if (w == alt) return 1.0
        // A stem of 4 letters at least: «буду» and «буди» share only «буд».
        if (wStem.length >= 4 && wStem == altStem) return 0.97
        // By letters only a slip: the same first two letters («выключи» is not «включи»), and not another form of the
        // word that merely goes on («включил» is a statement, not «включи»).
        if (w.length >= 5 && alt.length >= 5 && w[0] == alt[0] && w[1] == alt[1] && !w.startsWith(alt) && !alt.startsWith(w)) {
            val s = similarity(w, alt)
            if (s >= 0.8) return s * 0.95
        }
        return 0.0
    }
}

/**
 * GOLOS K71: one example phrase of a request, with slots: «найди в {app} {query}», «позвони {name}», «таймер на {n}
 * unit=минут|минуты|секунд». A word with «|» takes any of its forms; «?» at the end: it may be missing; «:0.9» after a
 * form: that form counts for less (a verb that means it less surely); «name=» in front: the word said is kept as [name].
 */
class Template(val kind: FuzzyIntent.Kind, example: String) {
    sealed interface Part

    class Word(val alts: List<Pair<String, Double>>, val optional: Boolean, val capture: String?) : Part {
        /** The stems of [alts], once. */
        val stems: List<String> = alts.map { Fuzzy.stem(it.first) }
    }

    class Slot(val type: SlotType) : Part

    enum class SlotType(val max: Int) { APP(2), QUERY(6), NAME(3), N(2), PAGE(3) }

    val parts: List<Part> = example.trim().split(Regex("\\s+")).map { tok ->
        if (tok.startsWith("{") && tok.endsWith("}")) {
            Slot(SlotType.valueOf(tok.substring(1, tok.length - 1).uppercase()))
        } else {
            val optional = tok.endsWith("?")
            var body = tok.removeSuffix("?")
            var capture: String? = null
            if ('=' in body) {
                capture = body.substringBefore('=')
                body = body.substringAfter('=')
            }
            val alts = body.split('|').map { a -> if (':' in a) a.substringBefore(':') to a.substringAfter(':').toDouble() else a to 1.0 }
            Word(alts, optional, capture)
        }
    }

    override fun toString(): String = "$kind"
}

/** GOLOS K71: what a slot of a [Template] took from the phrase, and how sure the match is. */
class Matched(val template: Template, val score: Double, val slots: Map<String, String>, val app: AppNames.App?)

/**
 * GOLOS K71: aligns a phrase with a [Template]. Each template word is found in the phrase in order (its forms, the
 * stem, or by letters), each slot takes one or more words, and a word of the phrase the template has no place for costs
 * a little (a filler: «мне», «сейчас») or much (anything else). The score is 1 minus all the losses: 1.0 is the example
 * itself; a slip of recognition in one word costs about 0.05-0.2, a word too many 0.3.
 */
internal class Aligner(private val words: List<String>) {
    private val stems = arrayOfNulls<String>(words.size)

    private fun stemOf(j: Int): String = stems[j] ?: Fuzzy.stem(words[j]).also { stems[j] = it }

    /** How well each word of the phrase is each template word, worked out once per phrase. */
    private val simCache = HashMap<String, Double>()

    private val appCache = HashMap<String, AppNames.Hit?>()
    private val pageCache = HashMap<String, Pair<String, Double>?>()

    private class Best(val loss: Double, val slots: Map<String, String>, val app: AppNames.App?)

    fun match(t: Template): Matched? {
        val memo = HashMap<Long, Best?>()
        fun go(i: Int, j: Int): Best? {
            val key = i.toLong() * 1000 + j
            if (memo.containsKey(key)) return memo[key]
            var best: Best? = null
            fun offer(b: Best?) {
                if (b != null && (best == null || b.loss > best!!.loss)) best = b
            }
            if (i == t.parts.size && j == words.size) {
                memo[key] = Best(0.0, emptyMap(), null)
                return memo[key]
            }
            // A word of the phrase the template has no place for.
            if (j < words.size) go(i, j + 1)?.let { offer(Best(it.loss - skipCost(words[j]), it.slots, it.app)) }
            if (i < t.parts.size) {
                when (val p = t.parts[i]) {
                    is Template.Word -> {
                        if (p.optional) offer(go(i + 1, j))
                        if (j < words.size) {
                            val w = words[j]
                            var sim = 0.0
                            val ws = stemOf(j)
                            for ((k, aw) in p.alts.withIndex()) {
                                val one = simCache.getOrPut(aw.first + "\u0000" + j) { Fuzzy.word(w, aw.first, ws, p.stems[k]) }
                                sim = maxOf(sim, one * aw.second)
                            }
                            if (sim > 0.0) {
                                go(i + 1, j + 1)?.let { rest ->
                                    val slots = if (p.capture != null) rest.slots + (p.capture to w) else rest.slots
                                    offer(Best(rest.loss - (1.0 - sim), slots, rest.app))
                                }
                            }
                        }
                    }
                    is Template.Slot -> {
                        for (len in 1..p.type.max) {
                            if (j + len > words.size) break
                            val span = words.subList(j, j + len)
                            val (q, value, app) = slot(p.type, span) ?: continue
                            go(i + 1, j + len)?.let { rest ->
                                offer(Best(rest.loss - (1.0 - q), rest.slots + (p.type.name.lowercase() to value), app ?: rest.app))
                            }
                        }
                    }
                }
            }
            memo[key] = best
            return best
        }
        val b = go(0, 0) ?: return null
        return Matched(t, 1.0 + b.loss, b.slots, b.app)
    }

    /** How sure a slot of [type] is of [span] (and what it took), or null when the words cannot fill it. */
    private fun slot(type: Template.SlotType, span: List<String>): Triple<Double, String, AppNames.App?>? {
        val text = span.joinToString(" ")
        if (span.any { it == "," || it in JOINTS }) return null
        return when (type) {
            Template.SlotType.APP -> {
                val hit = appCache.getOrPut(text) { AppNames.find(text) } ?: return null
                Triple(hit.score, hit.app.say, hit.app)
            }
            Template.SlotType.QUERY -> if (span.all { w -> w.length <= 40 && w.any { it.isLetterOrDigit() } }) Triple(1.0, text, null) else null
            Template.SlotType.NAME -> {
                if (span.any { !NAME_WORD.matches(it) || it in NOT_NAMES }) return null
                Triple(1.0, text, null)
            }
            Template.SlotType.N -> {
                // «десять», «семь тридцать», «7:30»: number words as digits (the quick commands' own [QuickParser.numbers]),
                // looked at only when every word is a number or a number word.
                if (span.any { w -> !w[0].isDigit() && w !in NUMBER_WORDS }) return null
                val v = com.phoneuse.agent.QuickParser.numbers(text)
                if (NUMBER.matches(v)) Triple(1.0, v, null) else null
            }
            Template.SlotType.PAGE -> {
                val hit = pageCache.getOrPut(text) { Pages.find(text) } ?: return null
                Triple(hit.second, hit.first, null)
            }
        }
    }

    /** A joint («и», «потом») the template has no place for ends the match: two requests are never read as one. */
    private fun skipCost(w: String): Double = when (w) {
        in JOINTS -> 1.0
        in FILLERS -> FILLER_COST
        else -> WORD_COST
    }

    companion object {
        /** A word the template has no place for: a filler costs almost nothing, any other word much. */
        const val FILLER_COST = 0.03
        const val WORD_COST = 0.3

        val FILLERS = setOf(
            "мне", "ка", "сейчас", "щас", "там", "тут", "здесь", "быстро", "быстренько", "скорее", "это", "уже", "вот", "же",
            "ли", "бы", "мой", "мою", "моего", "моей", "моему", "нам", "пожалуйста", "срочно", "просто", "только", "сразу",
            "у", "меня", "ещё", "еще", "разок", "плиз", "please", "the", "my", "me",
        )

        /** A slot never takes a joint of two requests: «найди кофе и позвони маме» is not one search. */
        val JOINTS = setOf("и", "а", "потом", "затем", "после", "then", "and")

        /** The words [com.phoneuse.agent.QuickParser.numbers] turns into digits (minutes and hours up to 59). */
        private val NUMBER_WORDS = setOf(
            "ноль", "нуль", "один", "одна", "одну", "два", "две", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять",
            "десять", "одиннадцать", "двенадцать", "тринадцать", "четырнадцать", "пятнадцать", "шестнадцать", "семнадцать",
            "восемнадцать", "девятнадцать", "двадцать", "тридцать", "сорок", "пятьдесят",
        )

        private val NAME_WORD = Regex("^[а-яa-z][а-яa-z'-]*$")
        private val NUMBER = Regex("^\\d{1,3}(?::\\d{2}|\\s\\d{2})?$")

        /** Words that are not a person's name after «позвони». */
        val NOT_NAMES = setOf(
            "мне", "ей", "ему", "им", "ней", "нему", "ним", "него", "нее", "тебе", "нам", "вам", "туда", "сюда", "кому",
            "кому-нибудь", "кто", "в", "на", "по", "через", "номер", "номеру", "видео", "такси", "завтра", "потом", "срочно",
            "me", "him", "her", "them", "back", "there",
        )
    }
}

/** GOLOS K71: the Settings pages by the words the exact rule ([com.phoneuse.agent.QuickParser.settingsPage]) knows. */
internal object Pages {
    /** A page's spoken names → the word the exact rule reads for it («открой настройки <word>»). */
    private val NAMES: Map<String, String> = linkedMapOf(
        "вайфай" to "вайфай", "вайфая" to "вайфай", "вифи" to "вайфай", "wifi" to "вайфай", "интернет" to "вайфай", "интернета" to "вайфай",
        "блютуз" to "блютуз", "блютуса" to "блютуз", "блютус" to "блютуз", "блютуза" to "блютуз", "bluetooth" to "блютуз",
        "батарея" to "батарея", "батарею" to "батарея", "батареи" to "батарея", "аккумулятор" to "батарея", "зарядка" to "батарея", "зарядку" to "батарея",
        "экран" to "экран", "экрана" to "экран", "яркость" to "яркость", "яркости" to "яркость", "дисплей" to "экран",
        "звук" to "звук", "звука" to "звук", "звуки" to "звук",
        "уведомления" to "уведомления", "уведомлений" to "уведомления", "оповещения" to "уведомления",
        "память" to "память", "памяти" to "память", "хранилище" to "память",
        "геолокация" to "геолокация", "геолокацию" to "геолокация", "геолокации" to "геолокация", "местоположение" to "геолокация",
        "gps" to "геолокация", "джипиэс" to "геолокация",
        "о телефоне" to "о телефоне", "сведения о телефоне" to "о телефоне",
    )

    /** The page [words] name, with how sure (by letters for a long single word), or null. */
    fun find(words: String): Pair<String, Double>? {
        NAMES[words]?.let { return it to 1.0 }
        if (' ' in words || words.length < 5) return null
        var best: Pair<String, Double>? = null
        for ((name, page) in NAMES) {
            if (name.length < 5 || ' ' in name) continue
            val s = Fuzzy.similarity(words, name)
            if (s >= 0.8 && (best == null || s * 0.95 > best.second)) best = page to s * 0.95
        }
        return best
    }
}
