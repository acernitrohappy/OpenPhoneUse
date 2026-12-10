package com.phoneuse.service

import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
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
        val texts = e.text.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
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
            desc = (e.contentDescription ?: src?.contentDescription)?.toString(),
            viewId = src?.viewIdResourceName,
            hint = src?.hintText?.toString(),
            editable = src?.isEditable == true,
            password = e.isPassword || src?.isPassword == true,
            x = if (bounds.isEmpty()) null else bounds.centerX(),
            y = if (bounds.isEmpty()) null else bounds.centerY(),
            direction = direction,
            typed = if (kind == DemoEvent.Kind.TEXT) texts.joinToString(" ") else null,
            at = e.eventTime,
        )
    }
}
