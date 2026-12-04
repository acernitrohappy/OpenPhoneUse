package com.phoneuse.pc

import java.net.Inet6Address
import java.net.InetAddress

/**
 * GOLOS K37: the address of the owner's computer ("ГОЛОС ПК", pc/golos-bridge) as typed in Settings → AI → My
 * computer, and the pairing code shown in its window. The phone talks to the computer only on the home network:
 * loopback, the private IPv4 ranges (10/8, 172.16/12, 192.168/16, so also the emulator's host 10.0.2.2), IPv6
 * link-local and unique-local, `localhost` and `.local` names. A public address is refused (and [LanDns] drops any
 * public address a name resolves to), so nothing the agent sees can reach the internet through this route.
 */
object PcAddress {
    /** golos-bridge's port (pc/golos-bridge/golos_bridge.py DEFAULT_PORT). */
    const val DEFAULT_PORT = 11500

    /** The code's letters: no I, O, 0, 1 (read off a screen); 20 of them = 100 bits. Same as the bridge's ALPHABET. */
    const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val CODE_LENGTH = 20

    sealed interface Parsed {
        /** [base] is the https base: scheme, host, port and a slash. */
        data class Ok(val base: String, val host: String, val port: Int) : Parsed
        data object Invalid : Parsed
        /** An address outside the home network. */
        data object Public : Parsed
    }

    /**
     * [raw] as typed: `192.168.1.20`, `192.168.1.20:11500`, the same with the https scheme and a path, `my-pc.local`,
     * `[fd00::5]:11500`.
     * The scheme is always https (the bridge speaks nothing else); a path is dropped. [allowPublic] is false in the app.
     */
    fun parse(raw: String, allowPublic: Boolean = false): Parsed {
        var t = raw.trim()
        if (t.isEmpty()) return Parsed.Invalid
        t = t.removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore('?')
        if (t.isEmpty()) return Parsed.Invalid
        val host: String
        val portText: String?
        if (t.startsWith("[")) {
            val end = t.indexOf(']')
            if (end < 0) return Parsed.Invalid
            host = t.substring(1, end)
            portText = t.substring(end + 1).takeIf { it.isNotEmpty() }?.let { if (it.startsWith(":")) it.substring(1) else return Parsed.Invalid }
            if (!host.contains(':') || host.any { !(it.isLetterOrDigit() || it == ':' || it == '.' || it == '%') }) return Parsed.Invalid
        } else {
            if (t.count { it == ':' } > 1) return Parsed.Invalid
            host = t.substringBefore(':').lowercase()
            portText = if (t.contains(':')) t.substringAfter(':') else null
            if (!HOST_NAME.matches(host)) return Parsed.Invalid
        }
        val port = if (portText == null) DEFAULT_PORT else portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return Parsed.Invalid
        if (!allowPublic && !localName(host)) return Parsed.Public
        val shown = if (host.contains(':')) "[$host]" else host
        return Parsed.Ok("https://$shown:$port/", host, port)
    }

    /** Whether [host] (a name or an address literal) is on the home network by its look alone. */
    fun localName(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h == "localhost" || h.endsWith(".local")) return true
        ipv4(h)?.let { return privateV4(it) }
        if (h.contains(':')) return runCatching { private(InetAddress.getByName(h)) }.getOrDefault(false) // a literal: no lookup
        // A one-word name (the computer's name on the network): its addresses are checked by [LanDns].
        return HOST_NAME.matches(h) && !h.contains('.') && h.any { it.isLetter() }
    }

    /** Loopback, private IPv4, IPv6 link-local or unique-local (fc00::/7); never a public address. */
    fun private(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isLinkLocalAddress) return true
        val b = address.address
        if (address is Inet6Address) {
            // An IPv4-mapped address counts as its IPv4 address.
            if (b.size == 16 && (0 until 10).all { b[it].toInt() == 0 } && b[10].toInt() == -1 && b[11].toInt() == -1) {
                return privateV4(IntArray(4) { b[12 + it].toInt() and 0xFF })
            }
            return (b[0].toInt() and 0xFE) == 0xFC
        }
        return b.size == 4 && privateV4(IntArray(4) { b[it].toInt() and 0xFF })
    }

    private fun privateV4(p: IntArray): Boolean = when {
        p[0] == 127 || p[0] == 10 -> true
        p[0] == 192 && p[1] == 168 -> true
        p[0] == 172 && p[1] in 16..31 -> true
        p[0] == 169 && p[1] == 254 -> true
        else -> false
    }

    private fun ipv4(h: String): IntArray? {
        val parts = h.split('.')
        if (parts.size != 4) return null
        val n = parts.map { s -> s.takeIf { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }?.toInt() ?: return null }
        return if (n.all { it in 0..255 }) n.toIntArray() else null
    }

    /** The code as typed (any case, spaces, dashes) as its 20 letters, or null when it cannot be a pairing code. */
    fun code(raw: String): String? {
        val c = raw.uppercase().filterNot { it == ' ' || it == '-' || it == '\t' || it == '\n' }
        return c.takeIf { it.length == CODE_LENGTH && it.all { ch -> ch in CODE_ALPHABET } }
    }

    /** XXXX-XXXX-XXXX-XXXX-XXXX, as the computer shows it. */
    fun shownCode(code: String): String = code.chunked(4).joinToString("-")

    /** The address as Settings shows it: `192.168.1.20:11500`. */
    fun shown(base: String): String = base.removePrefix("https://").removeSuffix("/")

    private val HOST_NAME = Regex("[a-z0-9]([a-z0-9-]{0,62})(\\.[a-z0-9]([a-z0-9-]{0,62}))*")
}
