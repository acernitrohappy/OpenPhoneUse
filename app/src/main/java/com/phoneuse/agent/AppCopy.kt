package com.phoneuse.agent

import com.phoneuse.i18n.tr

/**
 * GOLOS K73: one app installed twice. ColorOS («Клонирование приложений»), MIUI («Двойные приложения») and Android's
 * own clone or work profile put a second copy of the same package in another user profile (often user 999); the
 * launcher shows both icons, and getLaunchIntentForPackage opens only the phone's own. [DeviceController.appCopies]
 * numbers the copies ([MAIN] the phone's own, 1… the others), [choose] picks one from what the user said, and
 * when it cannot, GOLOS asks «Какой Instagram: основной или копию?». Also a choice between two different apps of the
 * same family (WhatsApp and WhatsApp Business: [AppPick]). Pure, tested on the JVM.
 */
object AppCopy {
    /** The phone's own copy. */
    const val MAIN = 0

    /** Which copy the user asked for. */
    enum class Want { ANY, MAIN, COPY }

    /** An app's name with the copy words taken out («второй инстаграм» → «инстаграм», [Want.COPY]). */
    data class Named(val name: String, val want: Want)

    sealed interface Choice {
        data class Open(val copy: Int) : Choice

        /** Several copies and nothing said: ask ([question]). */
        data object Ask : Choice
    }

    private val COPY_WORDS = setOf(
        "второй", "вторую", "второе", "второго", "втором", "вторая", "2",
        "копия", "копию", "копии", "копией", "клон", "клона", "клоне", "клонированный", "клонированную",
        "двойник", "двойника", "дубль", "дубликат", "дублированный", "параллельный",
        "copy", "clone", "second", "dual", "twin", "복제본", "복제",
    )

    private val MAIN_WORDS = setOf(
        "основной", "основную", "основное", "основного", "основном", "первый", "первую", "первое", "первого", "1",
        "обычный", "обычную", "обычное", "простой", "простую", "простое", "главный", "главную", "родной", "родную",
        "оригинал", "оригинальный", "настоящий",
        "main", "first", "original", "primary", "regular", "기본",
    )

    private fun words(s: String): List<String> =
        s.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /** [name] without the copy words, and which copy they asked for (the name itself when nothing else is left). */
    fun parse(name: String): Named {
        val all = words(name)
        val copy = all.any { it in COPY_WORDS }
        val main = all.any { it in MAIN_WORDS }
        val rest = all.filter { it !in COPY_WORDS && it !in MAIN_WORDS }
        if (rest.isEmpty() || copy == main) return Named(name.trim(), Want.ANY)
        return Named(rest.joinToString(" "), if (copy) Want.COPY else Want.MAIN)
    }

    /** The answer to [question]: «основной/первый/обычный» → [Want.MAIN], «копию/второй/клон/двойник» → [Want.COPY]; else null. */
    fun answer(text: String): Want? {
        val all = words(text)
        val copy = all.any { it in COPY_WORDS }
        val main = all.any { it in MAIN_WORDS }
        return when {
            copy && !main -> Want.COPY
            main && !copy -> Want.MAIN
            else -> null
        }
    }

    /**
     * Which copy to open of an app whose [copies] the launcher shows: the one asked for ([want]), else the one
     * already chosen in this task ([remembered]), else the only one; several and nothing said → [Choice.Ask]. A copy
     * asked for that is not there opens the phone's own.
     */
    fun choose(copies: List<Int>, want: Want, remembered: Int?): Choice {
        val others = copies.filter { it != MAIN }
        return when {
            want == Want.COPY -> Choice.Open(others.firstOrNull() ?: MAIN)
            want == Want.MAIN -> Choice.Open(MAIN)
            remembered != null && remembered in copies -> Choice.Open(remembered)
            others.isEmpty() -> Choice.Open(MAIN)
            MAIN !in copies && others.size == 1 -> Choice.Open(others[0])
            else -> Choice.Ask
        }
    }

    /** The open_app copy for the model's call: its «copy» number, else the copy words of its name, else the task's choice. */
    fun forCall(explicit: Int?, want: Want, remembered: Int?): Int = when {
        explicit != null && explicit >= MAIN -> explicit
        want == Want.COPY -> remembered?.takeIf { it != MAIN } ?: 1
        want == Want.MAIN -> MAIN
        else -> remembered ?: MAIN
    }

    fun question(label: String): String = tr("Which $label: the main one or the copy?", "어느 $label: 기본 앱 아니면 복제본?")

    val options: List<String> get() = listOf(tr("The main one", "기본 앱"), tr("The copy", "복제본"))
}

/**
 * GOLOS K73: one of several apps the user's words matched ([QuickApps.Found.Many]), from their answer. WhatsApp and
 * WhatsApp Business get their own question («Обычный WhatsApp или Business?»). Pure, tested on the JVM.
 */
object AppPick {
    const val WHATSAPP = "com.whatsapp"
    const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    private val BUSINESS = setOf("бизнес", "business", "бизнеса", "бизнесе", "w4b", "деловой", "рабочий")
    private val PLAIN = setOf("обычный", "обычного", "простой", "простого", "личный", "основной", "обыкновенный", "regular", "personal", "plain")

    private fun words(s: String): List<String> =
        s.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /** The two WhatsApps, and nothing else. */
    fun isWhatsAppPair(apps: List<AppInfo>): Boolean =
        apps.map { it.packageName }.toSet() == setOf(WHATSAPP, WHATSAPP_BUSINESS)

    fun question(apps: List<AppInfo>): String =
        if (isWhatsAppPair(apps)) {
            tr("The regular WhatsApp or Business?", "일반 WhatsApp 아니면 Business?")
        } else {
            val names = apps.joinToString(", ") { it.label }
            tr("Found several apps: $names. Which one should I open?", "앱이 여러 개 있어요: $names. 어느 것을 열까요?")
        }

    fun options(apps: List<AppInfo>): List<String> =
        if (isWhatsAppPair(apps)) listOf(tr("Regular WhatsApp", "일반 WhatsApp"), "WhatsApp Business") else apps.take(4).map { it.label }

    /**
     * The app [answer] names among [apps], or null: its whole label (the longest one that fits), «бизнес» for
     * WhatsApp Business, «обычный/простой» for the plain one (the shortest label), «первый/второй» by place.
     */
    fun pick(answer: String, apps: List<AppInfo>): AppInfo? {
        if (apps.isEmpty()) return null
        val said = words(answer)
        if (said.isEmpty()) return null
        if (said.any { it in BUSINESS }) {
            apps.firstOrNull { it.packageName == WHATSAPP_BUSINESS }?.let { return it }
            apps.filter { w -> words(w.label).any { it in BUSINESS } }.singleOrNull()?.let { return it }
        }
        val byLabel = apps.filter { app -> words(app.label).let { l -> l.isNotEmpty() && said.containsAll(l) } }
        byLabel.maxByOrNull { words(it.label).size }?.let { best ->
            if (byLabel.count { words(it.label).size == words(best.label).size } == 1) return best
        }
        if (said.any { it in PLAIN }) {
            apps.firstOrNull { it.packageName == WHATSAPP }?.takeIf { isWhatsAppPair(apps) }?.let { return it }
            val shortest = apps.minOf { words(it.label).size }
            apps.filter { words(it.label).size == shortest }.singleOrNull()?.let { return it }
        }
        if (said.any { it == "второй" || it == "вторую" || it == "second" }) return apps.getOrNull(1)
        if (said.any { it == "первый" || it == "первую" || it == "first" }) return apps.getOrNull(0)
        return null
    }
}
