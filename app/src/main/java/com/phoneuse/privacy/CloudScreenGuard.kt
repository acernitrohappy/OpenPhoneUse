package com.phoneuse.privacy

import com.phoneuse.agent.ScreenPrivacy
import com.phoneuse.agent.UserGate
import com.phoneuse.i18n.tr
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.RiskGuard

/**
 * The screen gate of a run on a cloud model (GOLOS K20, audit finding 4). The screen of each app goes to the provider
 * only after the user said yes for that app on a card ("Send the screen of <app> to the cloud model <name>?"), once
 * per app and run; a "no" keeps that app's screens on the phone for the rest of the run. The apps that hold the most
 * private data are closed and never asked about: messengers, text messages, the phone and contacts, the gallery, mail,
 * banks and wallets, and the notification shade ([isClosed]). The model asking to "not go around the cards through the
 * screen" used to be a request in the prompt; this is the lock. A local run has no such gate.
 */
class CloudScreenGuard(private val cloud: CloudModel, private val gate: UserGate) : ScreenPrivacy {
    private val allowed = HashSet<String>()
    private val refused = HashSet<String>()

    override suspend fun refusal(packageName: String?, label: suspend () -> String): String? {
        // K24 F3: a screen whose app is not known (a launch still in progress, the shade over it) could be any app,
        // a closed one too: it never goes, and no "yes" for it can open the next unknown screen.
        val pkg = packageName?.lowercase() ?: return UNKNOWN_APP
        // The assistant's own chat and cards: what they show is this conversation, which the cloud model already has.
        if (pkg == OWN_PACKAGE || pkg.startsWith("$OWN_PACKAGE.")) return null
        if (!cloud.allowed()) return CLOUD_OFF
        if (isClosed(pkg)) return CLOSED
        if (pkg in allowed) return null
        if (pkg !in refused && gate.confirm(RiskCategory.SEND, ask(label(), cloud.name))) {
            allowed += pkg
            return null
        }
        refused += pkg
        return REFUSED
    }

    companion object {
        private const val OWN_PACKAGE = com.phoneuse.BuildConfig.APPLICATION_ID

        const val CLOSED =
            "PRIVATE APP: the screens of messengers, text messages, the phone, contacts, the gallery, mail, banking apps " +
                "and the notification shade never go to a cloud model, so this screen was not read and nothing on it can " +
                "be operated. Do not try other ways in (screenshots, other tools). Tell the user to do this part " +
                "themselves or to use the local model."
        const val UNKNOWN_APP =
            "NOT SENT: it is not known which app this screen belongs to (an app still opening, or this assistant's own " +
                "screen), so it was not read. Open the app you need, or wait a moment and look again (get_screen); do not " +
                "try other ways in."
        const val REFUSED =
            "NOT SENT: the user did not allow sending this app's screen to the cloud model, so it was not read. Do not " +
                "try other ways in; finish and tell the user it stays on the phone."
        const val CLOUD_OFF =
            "NOT SENT: the cloud model is not allowed (Settings › Privacy › Allow the cloud model is off), so the screen " +
                "was not read. Tell the user."

        /** The card's text: "Send the screen of <app> to the cloud model <name>?". */
        fun ask(app: String, model: String): String =
            tr("Send the screen of $app to the cloud model $model?", "$app 화면을 클라우드 모델 $model(으)로 보낼까요?")

        /** SMS apps, galleries, mail apps and the system UI (the notification shade, quick settings, the lock screen). */
        private val CLOSED_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging",
            "com.sec.android.gallery3d", "com.google.android.apps.photos", "com.android.gallery3d", "com.miui.gallery",
            "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider",
            "com.yahoo.mobile.client.android.mail", "ch.protonmail.android", "com.yandex.mail", "ru.mail.mailapp",
            "com.facebook.orca", "com.instagram.android", "com.discord", "com.slack", "com.vkontakte.android",
            "com.revolut.revolut", "com.paypal.android.p2pmobile", "com.transferwise.android", "com.google.android.apps.walletnfcrel",
        )

        /** Words in a package name that mark a bank, a wallet or a payment app. */
        private val MONEY_PARTS = Regex("""bank|wallet|(?<![a-z])pay(?![a-z])|bancolombia|nequi|daviplata""")

        /** Whether the screens of [packageName] never go to a cloud model. */
        fun isClosed(packageName: String): Boolean {
            val pkg = packageName.lowercase()
            return pkg in CLOSED_PACKAGES || RiskGuard.isMessengerPackage(pkg) || RiskGuard.isCallPackage(pkg) ||
                RiskGuard.isPayPackage(pkg) || MONEY_PARTS.containsMatchIn(pkg)
        }
    }
}
