package com.phoneuse.service

import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.phoneuse.agent.skills.DemoEvent

/**
 * GOLOS K86: an accessibility event of the owner's demonstration («смотри и запомни») as [com.phoneuse.agent.skills.PathDemo]
 * takes it: a touch (TYPE_VIEW_CLICKED: the element's text, description, view id), a scroll (TYPE_VIEW_SCROLLED: its
 * direction), a new window or app (TYPE_WINDOW_STATE_CHANGED), a text change (TYPE_VIEW_TEXT_CHANGED: only whether it
 * is a password field; its text is looked at for a code and dropped). Events of GOLOS itself ([own]) are not taken.
 */
internal object PathDemoEvents {
    fun of(e: AccessibilityEvent, own: String): DemoEvent? {
        val pkg = e.packageName?.toString() ?: return null
        if (pkg == own) return null
        val kind = when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> DemoEvent.Kind.CLICK
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> DemoEvent.Kind.SCROLL
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> DemoEvent.Kind.WINDOW
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> DemoEvent.Kind.TEXT
            else -> return null
        }
        if (kind == DemoEvent.Kind.WINDOW) return DemoEvent(kind, pkg, at = e.eventTime)
        val src = e.source
        val said = e.text.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
        val described = (e.contentDescription ?: src?.contentDescription)?.toString()?.takeIf { it.isNotBlank() }
        val editable = src?.isEditable == true
        val password = e.isPassword || src?.isPassword == true
        val click = kind == DemoEvent.Kind.CLICK
        // K90: a touch that came without words: the element's own, else the first ones inside it (never a field's value).
        val texts = if (click && said.isEmpty() && described == null && src != null && !editable && !password) wordsOf(src) else said
        val viewId = src?.viewIdResourceName
        val bounds = Rect().also { r -> src?.getBoundsInScreen(r) }
        val direction = if (kind == DemoEvent.Kind.SCROLL) {
            when {
                e.scrollDeltaY > 0 -> "down"
                e.scrollDeltaY < 0 -> "up"
                e.scrollDeltaX > 0 -> "right"
                e.scrollDeltaX < 0 -> "left"
                else -> null
            }
        } else {
            null
        }
        return DemoEvent(
            kind = kind,
            pkg = pkg,
            texts = if (kind == DemoEvent.Kind.TEXT) emptyList() else texts,
            desc = described,
            viewId = viewId,
            hint = src?.hintText?.toString(),
            editable = editable,
            password = password,
            x = if (bounds.isEmpty()) null else bounds.centerX(),
            y = if (bounds.isEmpty()) null else bounds.centerY(),
            direction = direction,
            // An empty field may answer with its hint.
            typed = if (kind == DemoEvent.Kind.TEXT) (if (src?.isShowingHintText == true) "" else texts.joinToString(" ")) else null,
            at = e.eventTime,
            sharedId = click && viewId != null && src != null && shared(src, viewId),
        )
    }

    /** The text or description of [node], else of the first elements inside it, in their order. */
    private fun wordsOf(node: AccessibilityNodeInfo): List<String> {
        val out = ArrayList<String>()
        var left = MAX_NODES
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (left-- <= 0 || out.size >= MAX_WORDS || n.isPassword || n.isEditable) return
            (n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription?.takeIf { it.isNotBlank() })?.let { out += it.toString().trim() }
            if (depth >= MAX_DEPTH) return
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(node, 0)
        return out
    }

    /** Whether [viewId] marks more than this element: a list's row, or another element of the same window. */
    private fun shared(node: AccessibilityNodeInfo, viewId: String): Boolean {
        var top = node
        var up = 0
        while (up++ < MAX_UP) {
            val parent = top.parent ?: break
            val cls = parent.className?.toString().orEmpty()
            if (LISTS.any { cls.endsWith(it) }) return true
            top = parent
        }
        return top.findAccessibilityNodeInfosByViewId(viewId).orEmpty().size != 1
    }

    private const val MAX_NODES = 40
    private const val MAX_WORDS = 4
    private const val MAX_DEPTH = 5
    private const val MAX_UP = 40
    private val LISTS = listOf("RecyclerView", "ListView", "GridView")
}
