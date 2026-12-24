package com.phoneuse.privacy

import com.phoneuse.agent.ScreenPrivacy
import com.phoneuse.agent.UserGate
import com.phoneuse.i18n.tr
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.risk.RiskCategory
import com.phoneuse.risk.RiskGuard
import com.phoneuse.screen.CompressedScreen

/**
 * The screen gate of a run on a cloud model (GOLOS K20, audit finding 4). The screen of each app goes to the provider
 * only after the user said yes for that app on a card ("Send the screen of <app> to the cloud model <name>?"), once
 * per app and run; a "no" keeps that app's screens on the phone for the rest of the run. The apps that hold the most
 * private data are closed and never asked about: messengers, text messages, the phone and contacts, the gallery, mail,
 * banks and wallets, and the notification shade ([isClosed]). The model asking to "not go around the cards through the
 * screen" used to be a request in the prompt; this is the lock. A local run has no such gate.
 *
 * GOLOS K80, the owner's paired computer ([CloudModel.computer]): never a cloud. Some screens never go to it, trusted
 * or not ([neverToComputer]: banks, payment apps and wallets, password managers and authenticators, text messages,
 * the notification shade and the lock screen; and any screen that shows a password or code field or a one-time code,
 * [SecretScreen]). Trusted ([CloudModel.trusted], "Trust my computer"): every other screen goes without a card, the
 * messengers', contacts', gallery's and mail's too: the computer is the owner's, in the owner's home network. Not
 * trusted: the cloud rules above, with "my computer" on the card. Action confirmations are not this gate's business
 * and do not change.
 *
 * GOLOS K89 (S3): [neverToComputer] and [SecretScreen] hold for a cloud model as well, before the card: a password, a code or
 * a password manager's screen goes to no model outside the phone, and no "yes" changes that.
 */
class CloudScreenGuard(private val cloud: CloudModel, private val gate: UserGate) : ScreenPrivacy {
    private val allowed = HashSet<String>()
    private val refused = HashSet<String>()

    override suspend fun refusal(packageName: String?, label: suspend () -> String): String? = decide(packageName, null, label)

    override suspend fun refusal(screen: CompressedScreen, label: suspend () -> String): String? =
        decide(screen.packageName, screen, label)

    private suspend fun decide(packageName: String?, screen: CompressedScreen?, label: suspend () -> String): String? {
        // K24 F3: a screen whose app is not known (a launch still in progress, the shade over it) could be any app,
        // a closed one too: it never goes, and no "yes" for it can open the next unknown screen.
        val pkg = packageName?.lowercase() ?: return UNKNOWN_APP
        // The assistant's own chat and cards: what they show is this conversation, which the cloud model already has.
        if (pkg == OWN_PACKAGE || pkg.startsWith("$OWN_PACKAGE.")) return null
        if (!cloud.allowed()) return CLOUD_OFF
        // K80, K89 (S3): never to any model outside the phone, before any card, whatever the owner's trust or yes.
        // K94: a bank or a password manager with an unknown package is known by its name.
        if (neverToComputer(pkg) || namedSecret(label(), pkg)) return if (cloud.computer) CLOSED_COMPUTER else CLOSED
        if (screen != null && SecretScreen.shows(screen)) {
            // A closed app of a cloud run keeps its own notice.
            return if (!cloud.computer && isClosed(pkg)) CLOSED else SECRET_SCREEN
        }
        if (cloud.computer && cloud.trusted()) return null
        if (isClosed(pkg)) return CLOSED
        if (pkg in allowed) return null
        if (pkg !in refused && gate.confirm(RiskCategory.SEND, ask(label(), cloud.name, cloud.computer))) {
            allowed += pkg
            return null
        }
        refused += pkg
        return REFUSED
    }

    companion object {
        private const val OWN_PACKAGE = com.phoneuse.BuildConfig.APPLICATION_ID

        const val CLOSED =
            "PRIVATE APP: the screens of messengers, text messages, the phone, contacts, the gallery, mail, banking apps, " +
                "password managers, authenticators and the notification shade never go to a cloud model, so this screen was not read and nothing on it can " +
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

        const val CLOSED_COMPUTER =
            "PRIVATE APP: the screens of banking and payment apps, wallets, password managers, authenticators, text " +
                "messages and the notification shade never go to the computer's model, so this screen was not read and " +
                "nothing on it can be operated. Do not try other ways in (screenshots, other tools). Tell the user to do " +
                "this part themselves."
        const val SECRET_SCREEN =
            "NOT SENT: this screen shows a password, PIN or code field or a one-time code, which never goes to a " +
                "model outside this phone, so it was not read. Do not try other ways in; tell the user to enter it themselves " +
                "(hand_to_user), then look again."

        /**
         * The card's text: "Send the screen of <app> to the cloud model <name>?"; for the owner's computer ([computer],
         * K80: not a cloud) "Send the screen of <app> to <name>?" and where to stop being asked.
         */
        fun ask(app: String, model: String, computer: Boolean = false): String = if (computer) {
            tr(
                "Send the screen of $app to $model?\nNot to be asked every time: Settings → My computer → Trust my computer.",
                "$app 화면을 $model(으)로 보낼까요?\n매번 묻지 않으려면: 설정 → 내 컴퓨터 → 내 컴퓨터 신뢰.",
            )
        } else {
            tr("Send the screen of $app to the cloud model $model?", "$app 화면을 클라우드 모델 $model(으)로 보낼까요?")
        }

        /** SMS apps, galleries, mail apps and the system UI (the notification shade, quick settings, the lock screen). */
        private val CLOSED_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging", "com.textra",
            "com.sec.android.gallery3d", "com.google.android.apps.photos", "com.android.gallery3d", "com.miui.gallery",
            "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider",
            "com.yahoo.mobile.client.android.mail", "ch.protonmail.android", "com.yandex.mail", "ru.mail.mailapp",
            "com.facebook.orca", "com.instagram.android", "com.discord", "com.slack", "com.vkontakte.android",
            "com.revolut.revolut", "com.paypal.android.p2pmobile", "com.transferwise.android", "com.google.android.apps.walletnfcrel",
        )

        /** Words in a package name that mark a bank, a wallet or a payment app. */
        private val MONEY_PARTS = Regex("""bank|wallet|(?<![a-z])pay(?![a-z])|bancolombia|nequi|daviplata""")

        /** K80: text messages (one-time codes come by SMS) and the system UI (the shade, the lock screen). */
        private val NEVER_COMPUTER_PACKAGES = setOf(
            "com.android.systemui",
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging", "com.textra",
            // Password managers and authenticators.
            "com.x8bit.bitwarden", "com.agilebits.onepassword", "com.lastpass.lpandroid", "com.dashlane", "proton.android.pass",
            "keepass2android.keepass2android", "com.kunzisoft.keepass.free", "com.kunzisoft.keepass.libre",
            "com.samsung.android.samsungpass", "com.google.android.apps.authenticator2", "com.authy.authy",
            "com.azure.authenticator", "org.fedorahosted.freeotp", "com.beemdevelopment.aegis", "ru.yandex.key",
            // K94
            "io.enpass.app", "com.callpod.android_apps.keeper", "com.duosecurity.duomobile", "com.siber.roboform", "com.safeincloud", "com.safeincloud.free",
            "com.zoho.vault", "com.twofasapp", "com.okta.android.auth", "io.ente.auth", "com.yubico.yubioath", "com.symantec.mobile.idsafe", "com.android.keepass",
        )

        /** Words in a package name that mark a password manager or an authenticator. */
        private val SECRET_PARTS = Regex("""passw|keepass|authenticator|enpass|nordpass|passbolt|roboform|freeotp|authy|safeincloud|yubi|(?<![a-z])(otp|2fa|totp|keeper|vault)(?![a-z])""")

        /** K94: the same by the app's name on the home screen. */
        private val SECRET_LABEL = Regex(
            """(?iu)парол|password|authenticator|аутентификатор|автентифікатор|удостоверител|enpass|1password|bitwarden|keepass|lastpass|dashlane|nordpass|roboform|duo mobile|(?<!\p{L})(?:keeper|authy|2fa)(?!\p{L})""",
        )

        private fun namedSecret(label: String, pkg: String): Boolean = SECRET_LABEL.containsMatchIn(label) || BankAppPolicy.isBlocked(pkg, label)

        /**
         * K80: whether the screens of [packageName] never go to a model outside the phone (the owner's computer, trusted or
         * not, and since K89 any cloud): banks, payment
         * apps and wallets ([BankAppPolicy], RiskGuard's pay apps), password managers and authenticators, text
         * messages, the notification shade.
         */
        fun neverToComputer(packageName: String): Boolean {
            val pkg = packageName.lowercase()
            return pkg in NEVER_COMPUTER_PACKAGES || SECRET_PARTS.containsMatchIn(pkg) || BankAppPolicy.isBlocked(pkg, null) ||
                RiskGuard.isPayPackage(pkg) || MONEY_PARTS.containsMatchIn(pkg) ||
                pkg in setOf("com.revolut.revolut", "com.paypal.android.p2pmobile", "com.transferwise.android", "com.google.android.apps.walletnfcrel")
        }

        /** Whether the screens of [packageName] never go to a cloud model. */
        fun isClosed(packageName: String): Boolean {
            val pkg = packageName.lowercase()
            return pkg in CLOSED_PACKAGES || RiskGuard.isMessengerPackage(pkg) || RiskGuard.isCallPackage(pkg) ||
                RiskGuard.isPayPackage(pkg) || MONEY_PARTS.containsMatchIn(pkg)
        }
    }
}
