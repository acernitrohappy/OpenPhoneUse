package com.phoneuse.eyesfree

import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode

/**
 * GOLOS K65: the element «нажми <текст>» means, by its words on the live screen: the same words first, then a label that
 * starts with them or holds all of them, then one that holds them inside (three letters at least). Among equals an
 * element that can be pressed wins, then the one higher on the screen. Never a guess by position: no words, no match.
 * Pure.
 */
internal object ElementFinder {
    private val PUNCT = Regex("[\\p{P}\\p{S}]+")
    private val SPACES = Regex("\\s+")

    fun norm(text: String): String =
        SPACES.replace(PUNCT.replace(text.lowercase().replace('ё', 'е'), " "), " ").trim()

    /** The index of the element [query] names on [screen], or null. */
    fun find(screen: CompressedScreen, query: String): Int? {
        val q = norm(query)
        if (q.isEmpty()) return null
        val words = q.split(' ')
        var best: Pair<Int, Double>? = null
        for ((i, node) in screen.elements) {
            if (!usable(node)) continue
            val label = norm(screen.fullLabels[i].orEmpty())
            if (label.isEmpty()) continue
            val score = when {
                label == q -> 4.0
                label.startsWith("$q ") -> 3.0
                words.all { w -> label.split(' ').any { it == w || (w.length >= 4 && it.startsWith(w)) } } -> 2.0
                q.length >= 3 && label.contains(q) -> 1.0
                else -> continue
            } + if (node.isActionable) 0.5 else 0.0
            if (best == null || score > best.second) best = i to score
        }
        return best?.first
    }

    /** The index of the element whose full label is exactly [label] (a numbered item said earlier), or null. */
    fun exact(screen: CompressedScreen, label: String): Int? {
        val want = norm(label)
        if (want.isEmpty()) return null
        return screen.elements.entries.firstOrNull { (i, n) -> usable(n) && norm(screen.fullLabels[i].orEmpty()) == want }?.key
    }

    /** On the screen and enabled; never an element under a window above. */
    private fun usable(n: UiNode): Boolean = n.enabled && !n.covered && !n.bounds.isEmpty
}
