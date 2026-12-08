package com.phoneuse.pc

import java.security.MessageDigest

/**
 * GOLOS K80, "a trusted personal computer" (the owner's decision, variant B): the paired GOLOS PC is the owner's own
 * machine on the home Wi-Fi, not a cloud. Once the owner says "yes" to "Trust this computer?", the screens of ordinary
 * apps go to its model without the per-app card (privacy/CloudScreenGuard); everything else stays as it was: personal
 * data cards (PrivacyGuard), every action confirmation (RiskGuard, ConfirmPolicyGate, MessengerGuard), banks,
 * payment apps, password managers, SMS, the notification shade and screens with password or code fields (never).
 *
 * The trust belongs to one certificate and one pairing code: [PcPairing.trustedFor] holds a hash of both, so a computer
 * with another certificate (a reinstall, a stand-in) or a new code is not trusted until the owner says yes again. A new
 * pairing always starts untrusted (its [PcPairing.trustedFor] is empty).
 */
object PcTrust {
    /** The key of the trust for the certificate [pin] and the code [code]. */
    fun key(pin: String, code: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest("golos-trust-v1|${pin.lowercase()}|$code".toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    /** Whether the owner trusts the computer of [p] (its certificate and code as they are now). */
    fun trusted(p: PcPairing?): Boolean {
        if (p == null || p.pin.isEmpty() || p.code.isEmpty() || p.trustedFor.isEmpty()) return false
        return MessageDigest.isEqual(p.trustedFor.toByteArray(), key(p.pin, p.code).toByteArray())
    }

    /** [p] trusted ([on]) or not. */
    fun set(p: PcPairing, on: Boolean): PcPairing = p.copy(trustedFor = if (on) key(p.pin, p.code) else "")

    /**
     * Whether the screens of a run on [inUse] may skip the card: the stored pairing (read again at each screen, so the
     * switch "Trust my computer" turned off stops the next screen at once) is the same computer and trusts it.
     */
    fun trustedNow(stored: PcPairing?, inUse: PcPairing): Boolean =
        stored != null && stored.pin == inUse.pin && stored.code == inUse.code && trusted(stored)
}
