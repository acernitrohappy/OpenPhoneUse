package com.phoneuse.agent

import java.net.URLDecoder

/**
 * What open_uri may open without a card (GOLOS K20, audit findings 1 and 3). The model writes the address, and text it
 * read (a page, a mail, a notification) can plant one:
 * - a `tel:` number with `*` or `#` is a USSD or MMI code ("**21*number#" forwards every call, and the one-time
 *   codes read out in them, to someone else): never opened ([refusal]);
 * - an address that can carry data out asks first, with the whole address on the card ([needsConfirm]): an http(s)
 *   link with a query or a fragment, an `intent:` with extras or a query, an `sms:`/`mms:` with a body, a `mailto:`
 *   with fields; after third-party text, every address does, except a bare Settings page and a plain `tel:` number
 *   (the dialer only shows it; its call button asks on its own CALL card).
 */
object UriRisk {
    const val SERVICE_CODE_REFUSAL =
        "USSD and MMI codes (numbers with * or #) are never dialled by the assistant: they can forward calls and codes " +
            "to someone else. Nothing was opened. Tell the user to dial it themselves if they really want to."

    /** A bare Settings action ("android.settings.WIFI_SETTINGS"): it opens a page and carries nothing. */
    private val SETTINGS_ACTION = Regex("""^android\.settings\.[A-Z_]+$""")

    /** A phone number as a dialer shows it: digits (at least [MIN_DIGITS]) with + * # spaces dashes dots or brackets. */
    private val NUMBER = Regex("""^[+*#]?[0-9*#][0-9*#\s().\-]*$""")
    private const val MIN_DIGITS = 3

    private val TYPED_EXTRA = Regex("""^[sbcdfil]\.""")

    /** Whether [text] reads as a phone number or a dialled code ("+359 888 123 456", "*21*5#"). */
    fun looksLikeNumber(text: String): Boolean = NUMBER.matches(text.trim()) && text.count(Char::isDigit) >= MIN_DIGITS

    /** A USSD or MMI code: a number with `*` or `#`. */
    fun isServiceCode(number: String): Boolean = '*' in number || '#' in number

    /** What the model gets for an `intent:` address that is not a plain link (K89, S1; the tool protocol is English). */
    const val INTENT_REFUSAL =
        "this intent: address is not opened: only links to view, dial, write a message or open a settings page are. " +
            "Nothing was opened. Do not try another spelling; to call, use the call tool or the dialer's button (the user " +
            "confirms it on a card)."

    /** Why [uri] is never opened, or null. */
    fun refusal(uri: String): String? {
        // K89 (S1): an intent: address may only view, dial, write or open Settings; never call, delete, install …
        if (IntentUri.isIntent(uri) && IntentUri.refused(uri)) return INTENT_REFUSAL
        val lower = target(uri).lowercase()
        val dialled = when {
            lower.startsWith("tel:") || lower.startsWith("voicemail:") -> lower.substringAfter(':')
            else -> return null
        }
        val encoded = "%23" in dialled || "%2a" in dialled
        return if (isServiceCode(dialled) || encoded || isServiceCode(decode(dialled))) SERVICE_CODE_REFUSAL else null
    }

    /** The address [uri] really opens: an `intent:` one's data with its scheme (K89), else [uri] itself. */
    private fun target(uri: String): String = IntentUri.data(uri) ?: uri.trim()

    /** The number of a `tel:` link, decoded, without its parameters; null for any other address. */
    fun telNumber(uri: String): String? {
        val raw = target(uri)
        if (!raw.lowercase().startsWith("tel:")) return null
        return decode(raw.substringAfter(':').substringBefore(';').substringBefore('?')).trim().ifEmpty { null }
    }

    private val SMS = Regex("""(?i)^(?:sms|smsto):(?://)?(\+?[0-9][0-9\s().\-]*)\?body=([^&#]*)$""")

    /**
     * K96: the number and the text of a plain SMS link, decoded for its card; null for a link with anything else in it
     * (several numbers, other fields), which is shown as it is.
     */
    fun sms(uri: String): Pair<String, String>? = SMS.find(uri.trim())?.let { m ->
        val text = decode(m.groupValues[2])
        if (text.isBlank()) null else m.groupValues[1].trim() to text
    }

    /** Whether opening [uri] asks first; [tainted]: the run has read text the user did not write. */
    fun needsConfirm(uri: String, tainted: Boolean): Boolean {
        val raw = uri.trim()
        val lower = raw.lowercase()
        if (SETTINGS_ACTION.matches(raw)) return false
        if (lower.startsWith("tel:")) return false
        if (tainted) return true
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") -> '?' in lower || '#' in lower
            lower.startsWith("intent:") -> {
                val data = lower.substringBefore("#intent;")
                val parts = lower.substringAfter("#intent;", "").split(';')
                '?' in data || parts.any { TYPED_EXTRA.containsMatchIn(it) }
            }
            lower.startsWith("sms:") || lower.startsWith("smsto:") || lower.startsWith("mms:") || lower.startsWith("mmsto:") ->
                "body=" in lower
            lower.startsWith("mailto:") -> '?' in lower
            else -> false
        }
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (e: IllegalArgumentException) {
        s
    }
}
