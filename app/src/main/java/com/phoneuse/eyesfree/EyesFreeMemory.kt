package com.phoneuse.eyesfree

import com.phoneuse.eyesfree.ScreenDescriber.Entry

/**
 * GOLOS K65: what was said last, between the user's phrases (each phrase is a run of its own): the numbered list that
 * «открой третий» counts in, and where «читай дальше» goes on. Kept in memory only (nothing on disk: it holds labels
 * of another app's screen), and only for [TTL_MS]; a new screen starts over.
 */
object EyesFreeMemory {
    /** After this long without a voice command the place is forgotten. */
    const val TTL_MS = 10 * 60 * 1000L

    private var numbered: List<Entry> = emptyList()
    private var numberedApp: String? = null
    private var reading: List<Entry> = emptyList()
    private var readingKey: Int = 0
    private var cursor = 0
    private var touched = 0L

    /** The clock (tests set a fixed one). */
    @Volatile var clock: () -> Long = System::currentTimeMillis

    @Synchronized fun reset() {
        numbered = emptyList()
        numberedApp = null
        reading = emptyList()
        readingKey = 0
        cursor = 0
        touched = 0L
    }

    @Synchronized private fun fresh() {
        val now = clock()
        if (touched != 0L && now - touched > TTL_MS) reset()
        touched = now
    }

    /** [entries] were said with numbers 1… on a screen of [pkg]. */
    @Synchronized fun said(pkg: String?, entries: List<Entry>) {
        fresh()
        numbered = entries
        numberedApp = pkg
    }

    /** Item [number] (1-based) of the list said last, and the app it was on; null when there is no such item. */
    @Synchronized fun item(number: Int): Pair<Entry, String?>? {
        fresh()
        return numbered.getOrNull(number - 1)?.let { it to numberedApp }
    }

    /** How many items the list said last has. */
    @Synchronized fun count(): Int = numbered.size

    @Synchronized fun hasList(): Boolean = numbered.isNotEmpty()

    /** A «прочитай всё» is going on (read recently, not reset): a bare «дальше» then means «читай дальше». */
    @Synchronized fun reading(): Boolean {
        if (touched != 0L && clock() - touched > TTL_MS) reset()
        return reading.isNotEmpty()
    }

    /**
     * The next portion of [size] of [all] (the screen of [pkg], read now). From the top when [restart], when the screen is
     * another one than before, or after the end. Returns the portion, the number of its first entry, whether the screen
     * changed since the last portion, and whether more is left.
     */
    @Synchronized fun portion(pkg: String?, all: List<Entry>, size: Int, restart: Boolean): Portion {
        fresh()
        val key = keyOf(pkg, all)
        val changed = reading.isNotEmpty() && key != readingKey
        if (restart || changed || key != readingKey || cursor >= all.size) cursor = 0
        reading = all
        readingKey = key
        val from = cursor
        val part = all.drop(from).take(size)
        cursor = from + part.size
        // «открой N» counts in what is being read: the numbers said are the reading's own.
        numbered = all
        numberedApp = pkg
        return Portion(part, from + 1, changed && !restart, cursor < all.size)
    }

    data class Portion(val entries: List<Entry>, val firstNumber: Int, val screenChanged: Boolean, val more: Boolean)

    /** A screen is the same one while its app and its words are (not their order on a list that moved a little). */
    private fun keyOf(pkg: String?, all: List<Entry>): Int = 31 * (pkg?.hashCode() ?: 0) + all.map { it.match }.toSet().hashCode()
}
