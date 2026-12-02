package com.phoneuse.i18n

/**
 * The Russian side of [tr]: looks up the English text in [LangRuData].
 *
 * Kotlin fills string templates ("$n files") before tr() is called, so those strings are found by pattern:
 * the English template "{0} files" becomes the regular expression `(.*?) files`, and what it captures goes
 * into the Russian template "Файлов: {0}". Exact strings are tried first, then templates from the most
 * literal text to the least. Text with no Russian stays English.
 */
internal object Russian {
    private val exact: HashMap<String, String> by lazy { HashMap<String, String>(2048).also(LangRuData::exact) }

    private class Template(val regex: Regex, val anchor: String, val ru: List<Any>)

    private val templates: List<Template> by lazy {
        val rows = ArrayList<Array<String>>(256).also(LangRuData::templates)
        rows.map { (en, ru, flags) -> compile(en, ru, numbersOnly = 'n' in flags) }
            .sortedByDescending { t -> t.anchorWeight }
            .map { it.template }
    }

    private class Compiled(val template: Template, val anchorWeight: Int)

    /** Recent results, so a template string redrawn many times is matched once. */
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 256
    }

    fun translate(en: String): String {
        exact[en]?.let { return it }
        synchronized(cache) { cache[en] }?.let { return it }
        val out = match(en) ?: en
        synchronized(cache) { cache[en] = out }
        return out
    }

    /** True when [en] has a Russian, exactly or by template. */
    fun has(en: String): Boolean = exact.containsKey(en) || match(en) != null

    private fun match(en: String): String? {
        for (t in templates) {
            if (!en.contains(t.anchor)) continue
            val m = t.regex.matchEntire(en) ?: continue
            return buildString {
                for (p in t.ru) if (p is Int) append(m.groupValues.getOrElse(p + 1) { "" }) else append(p as String)
            }
        }
        return null
    }

    private fun compile(en: String, ru: String, numbersOnly: Boolean): Compiled {
        val parts = parse(en)
        val hole = if (numbersOnly) "(\\d[\\d,.]*)" else "([\\s\\S]*?)"
        val pattern = parts.joinToString("") { if (it is Int) hole else Regex.escape(it as String) }
        val literals = parts.filterIsInstance<String>()
        val anchor = literals.maxByOrNull { it.length }.orEmpty()
        return Compiled(Template(Regex(pattern), anchor, parse(ru)), literals.sumOf { it.length })
    }

    /** "{0} of {1}" -> [0, " of ", 1]; "{{" and "}}" are literal braces. */
    internal fun parse(template: String): List<Any> {
        val out = ArrayList<Any>()
        val buf = StringBuilder()
        var i = 0
        while (i < template.length) {
            val c = template[i]
            when {
                template.startsWith("{{", i) -> { buf.append('{'); i += 2 }
                template.startsWith("}}", i) -> { buf.append('}'); i += 2 }
                c == '{' -> {
                    val end = template.indexOf('}', i)
                    val n = if (end > i) template.substring(i + 1, end).toIntOrNull() else null
                    if (n == null) {
                        buf.append(c)
                        i++
                    } else {
                        if (buf.isNotEmpty()) { out += buf.toString(); buf.setLength(0) }
                        out += n
                        i = end + 1
                    }
                }
                else -> { buf.append(c); i++ }
            }
        }
        if (buf.isNotEmpty()) out += buf.toString()
        return out
    }
}
