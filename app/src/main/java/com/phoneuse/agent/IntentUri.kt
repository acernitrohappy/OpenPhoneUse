package com.phoneuse.agent

import java.net.URLDecoder

/**
 * GOLOS K89 (audit finding S1): what an `intent:` address really does, read the way Android's Intent.parseUri reads it.
 * `intent:+359…#Intent;scheme=tel;action=android.intent.action.CALL;end` used to place a call without a card. Only a
 * short list of actions passes ([ALLOWED_ACTIONS], the Settings pages); everything else is refused: any other action in
 * any spelling (the value is percent-decoded once, as Android does, and compared exactly), a named component, a selector
 * (`SEL;`), an `intent:` inside the address, and the old `#action(…)` form. Pure.
 */
object IntentUri {
    private val ALLOWED_ACTIONS = setOf(
        "android.intent.action.VIEW", "android.intent.action.DIAL", "android.intent.action.SENDTO",
        // The battery page of Settings (QuickIntent).
        "android.intent.action.POWER_USAGE_SUMMARY",
    )
    private val SETTINGS_PAGE = Regex("""^android\.settings\.[A-Za-z_.]+$""")

    /** Whether an intent with [action] may be started (no action is VIEW, as Android reads it). */
    fun actionAllowed(action: String?): Boolean = action == null || action in ALLOWED_ACTIONS || SETTINGS_PAGE.matches(action)

    fun isIntent(uri: String): Boolean = uri.trim().lowercase().let { it.startsWith("intent:") || it.startsWith("android-app:") }

    /** Whether the `intent:` address [uri] is never opened. */
    fun refused(uri: String): Boolean {
        val raw = uri.trim()
        // Another way to write an intent; no app of ours makes one.
        if (!raw.lowercase().startsWith("intent:")) return true
        val hash = raw.lastIndexOf('#')
        // Without a fragment Android opens the address itself with VIEW: no app takes an intent: one.
        if (hash < 0) return true
        // Anything but "#Intent;" is read by the old parser: #action(android.intent.action.CALL)…
        if (!raw.startsWith("#Intent;", hash)) return true
        for (part in raw.substring(hash + "#Intent;".length).split(';')) {
            val key = part.substringBefore('=').trim().lowercase()
            when {
                key == "sel" || key == "component" -> return true
                key == "action" && !actionAllowed(decode(part.substringAfter('=', ""))) -> return true
            }
        }
        val inner = data(raw).orEmpty()
        // An intent inside: in the data (also percent-encoded, once or twice) or as the scheme.
        return listOf(inner, decode(inner), decode(decode(inner))).any { d ->
            val l = d.trim().lowercase()
            l.startsWith("intent:") || l.startsWith("android-app:") || "#intent;" in l || l.startsWith("javascript:") || l.startsWith("file:")
        }
    }

    /** The data an `intent:` address opens, with its `scheme=` in front («tel:+359…»); null for any other address. */
    fun data(uri: String): String? {
        val raw = uri.trim()
        if (!raw.lowercase().startsWith("intent:")) return null
        val hash = raw.lastIndexOf('#').let { if (it < 0) raw.length else it }
        val body = raw.substring("intent:".length, hash)
        val scheme = raw.substring(hash).split(';').lastOrNull { it.substringBefore('=').trim().lowercase() == "scheme" }
            ?.substringAfter('=', "")?.let(::decode)?.trim()
        return if (scheme.isNullOrEmpty()) body else "$scheme:$body"
    }

    /** Percent-decoded once; as it is when it cannot be. */
    private fun decode(s: String): String = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (e: IllegalArgumentException) {
        s
    }
}
