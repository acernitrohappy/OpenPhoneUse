package com.phoneuse.pc

/**
 * GOLOS K79: the pairing link ГОЛОС ПК shows as a QR code and on its pair.html page (pc/golos-bridge/golos_bridge.py
 * pair_link), so the owner does not copy 20 letters off the screen:
 *
 *     golos-pc://pair?a=192.168.0.108:11500&a=172.24.0.1:11500&c=<20 letters>&fp=<certificate sha256>&v=1
 *
 * Several `a` (the computer's addresses on the home network, tried in order), the code `c` and the SHA-256 `fp` of the
 * bridge's certificate. Pairing from a link still proves the code over the certificate seen (HMAC, [PcLink.pair]) and
 * also requires that certificate to be `fp`: a stand-in on the Wi-Fi that answers at the address shows another one.
 *
 * Nothing here logs: the link carries the code.
 */
object PcPairLink {
    const val SCHEME = "golos-pc"
    const val HOST = "pair"
    const val VERSION = "1"

    /** At most this many addresses are tried (the bridge lists a few: Wi-Fi, Ethernet, a virtual adapter). */
    const val MAX_ADDRESSES = 8
    private const val MAX_LENGTH = 1024

    data class Link(val addresses: List<PcAddress.Parsed.Ok>, val code: String, val pin: String) {
        /** The address the screen shows and the confirmation names (the first one). */
        val shownAddress: String get() = PcAddress.shown(addresses.first().base)

        /** No code in a log line or a crash report by accident. */
        override fun toString(): String = "PcPairLink.Link(${addresses.size} addresses)"
    }

    sealed interface Parsed {
        data class Ok(val link: Link) : Parsed
        /** Not a golos-pc://pair link at all. */
        data object NotALink : Parsed
        /** A link of a newer bridge, or no version. */
        data object Unsupported : Parsed
        data object NoAddress : Parsed
        /** An address that is not on the home network: the bridge never lists one, so the link is not its. */
        data object PublicAddress : Parsed
        data object BadAddress : Parsed
        data object BadCode : Parsed
        data object BadFingerprint : Parsed
    }

    /**
     * [raw] as scanned, tapped or pasted: the link alone or inside other text (a messenger message), any case in the
     * scheme, percent-escapes undone. Unknown parameters are ignored; a repeated `c`, `fp` or `v` makes it invalid.
     */
    fun parse(raw: String?): Parsed {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > MAX_LENGTH * 4) return Parsed.NotALink
        val start = text.indexOf("$SCHEME://", ignoreCase = true)
        if (start < 0) return Parsed.NotALink
        val link = text.substring(start).takeWhile { !it.isWhitespace() && it != '"' && it != '<' && it != '>' }
        if (link.length > MAX_LENGTH) return Parsed.NotALink
        val rest = link.substring(SCHEME.length + 3)
        val host = rest.substringBefore('?').trimEnd('/')
        if (!host.equals(HOST, ignoreCase = true) || !rest.contains('?')) return Parsed.NotALink
        // A link copied out of a web page can keep its "&amp;".
        val query = rest.substringAfter('?').substringBefore('#').replace("&amp;", "&")
        val params = mutableListOf<Pair<String, String>>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val k = decode(part.substringBefore('=')) ?: return Parsed.NotALink
            val v = decode(part.substringAfter('=', "")) ?: return Parsed.NotALink
            params += k.lowercase() to v
        }
        // c, fp and v once each: a link with two codes or two fingerprints is not the bridge's.
        if (listOf("c", "fp", "v").any { key -> params.count { it.first == key } > 1 }) return Parsed.NotALink
        fun single(key: String): String? = params.firstOrNull { it.first == key }?.second
        if (single("v") != VERSION) return Parsed.Unsupported
        val code = single("c")?.let(PcAddress::code) ?: return Parsed.BadCode
        val pin = single("fp")?.lowercase() ?: return Parsed.BadFingerprint
        if (pin.length != 64 || pin.any { it !in HEX }) return Parsed.BadFingerprint
        val rawAddresses = params.filter { it.first == "a" }.map { it.second }
        if (rawAddresses.isEmpty()) return Parsed.NoAddress
        if (rawAddresses.size > MAX_ADDRESSES) return Parsed.BadAddress
        val addresses = mutableListOf<PcAddress.Parsed.Ok>()
        for (a in rawAddresses) {
            if (a.contains('/') || a.contains('@')) return Parsed.BadAddress // an address and a port, nothing else
            when (val p = PcAddress.parse(a)) {
                is PcAddress.Parsed.Ok -> if (addresses.none { it.base == p.base }) addresses += p
                PcAddress.Parsed.Public -> return Parsed.PublicAddress
                PcAddress.Parsed.Invalid -> return Parsed.BadAddress
            }
        }
        return Parsed.Ok(Link(addresses, code, pin))
    }

    /** What the screen's fields show once a link is read: the first address and the code as the computer shows it. */
    data class Fields(val address: String, val code: String)

    fun fields(link: Link): Fields = Fields(link.shownAddress, PcAddress.shownCode(link.code))

    /** %XX escapes (a messenger may escape ':' or '[') in ASCII only; null for a broken escape or anything else. */
    private fun decode(s: String): String? {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) return null
                val b = s.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
                if (b !in 0x20..0x7E) return null
                out.append(b.toChar())
                i += 3
            } else {
                if (c.code !in 0x21..0x7E) return null
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private const val HEX = "0123456789abcdef"
}

/**
 * GOLOS K79: a golos-pc:// link that came from outside the app (tapped in a messenger, opened by another app) pairs
 * only after the owner says yes on the phone. Any app or web page can send such a link, so nothing is paired, stored
 * or sent before [confirm]; [decline] drops it. The screen shows [question] and the address it names.
 */
class PcPairLinkGate(raw: String?) {
    val parsed: PcPairLink.Parsed = PcPairLink.parse(raw)

    /** The link waiting for the owner's answer; null once answered, or when the link is not valid. */
    var pending: PcPairLink.Link? = (parsed as? PcPairLink.Parsed.Ok)?.link
        private set

    /** The owner said yes: the link to pair with, once (a second call gets null). */
    fun confirm(): PcPairLink.Link? = pending.also { pending = null }

    fun decline() {
        pending = null
    }
}
