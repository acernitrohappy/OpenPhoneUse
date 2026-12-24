package com.phoneuse.risk

import com.phoneuse.i18n.tr

/**
 * Banking, payment and crypto-wallet apps are out of the agent's reach (GOLOS K26, owner's decision). The agent may
 * open such an app when the user asks, and then the user carries on: its screen is never read for a model (local or
 * cloud) and nothing in it is tapped, typed, swiped or scrolled. Stronger than [RiskGuard]'s MONEY confirmation, and
 * not a setting: nothing turns it off. The list lives here in code; nothing is fetched and nothing is reported.
 *
 * An app is blocked when its package is in [KNOWN_PACKAGES], or when its package or launcher label reads as a bank,
 * a payment app or a wallet ([looksLikeBank]). The heuristic errs on the side of blocking: a false match only means
 * the agent hands that app to the user.
 */
object BankAppPolicy {
    /**
     * Package names checked against the stores (Google Play listings and their mirrors). An app whose package could not
     * be confirmed is left out and caught by its label instead ([KNOWN_LABEL_WORDS] and [looksLikeBank]).
     */
    val KNOWN_PACKAGES: Set<String> = setOf(
        // Russia
        "ru.sberbankmobile", // SberBank Online
        "com.idamob.tinkoff.android", // T-Bank (Tinkoff)
        "ru.vtb24.mobilebanking.android", // VTB Online
        "ru.alfabank.mobile.android", // Alfa-Bank
        "ru.yoo.money", // YooMoney
        "ru.nspk.mirpay", // Mir Pay
        // Ukraine
        "ua.privatbank.ap24", // Privat24 (PrivatBank)
        "com.ftband.mono", // monobank
        "com.fuib.android.spot.online", // PUMB Online
        // Colombia
        "com.todo1.mobile", // Bancolombia Personas
        "com.davivienda.daviviendaapp", // Davivienda
        "com.davivienda.daviplataapp", // DaviPlata
        "com.nequi.MobileApp", // Nequi
        // Spain
        "com.bbva.bbvacontigo", // BBVA Spain
        "es.bancosantander.apps", // Santander Spain
        "es.lacaixa.mobile.android.newwapicon", // CaixaBank Now
        // International money apps and wallets
        "com.revolut.revolut", // Revolut
        "com.transferwise.android", // Wise
        "com.paypal.android.p2pmobile", // PayPal
        "com.google.android.apps.walletnfcrel", // Google Wallet
        "com.google.android.apps.nbu.paisa.user", // Google Pay (India)
        "com.samsung.android.spay", // Samsung Wallet / Pay
        // Crypto
        "com.binance.dev", // Binance
        "com.wallet.crypto.trustapp", // Trust Wallet
        "io.metamask", // MetaMask
        "com.coinbase.android", // Coinbase
        // Korea (RiskGuard's pay and bank apps, from upstream)
        "com.kakaopay.app", // Kakao Pay
        "viva.republica.toss", // Toss (and Toss Bank)
        "com.naverfin.payapp", // Naver Pay
        "com.kbstar.kbbank", // KB Kookmin
        "com.shinhan.sbanking", // Shinhan
        "com.kakaobank.channel", // KakaoBank
        "com.wooribank.smart.npib", // Woori
        "com.kebhana.hanapush", // Hana
        "com.nh.smart.banking", // NH
    )

    /**
     * Brand names that do not read as a bank by themselves, matched as whole words of the launcher label (case
     * ignored): banks whose package could not be confirmed (DSK Bank, UniCredit Bulbank, Gazprombank, Raiffeisen are
     * caught by "bank"/"банк" in their package or label) and money apps named only by their brand.
     */
    private val KNOWN_LABEL_WORDS = setOf(
        "dsk", "пумб", "pumb", "приват24", "privat24", "monobank", "nequi", "daviplata", "davivienda", "bancolombia",
        "revolut", "paypal", "binance", "coinbase", "metamask", "сбербанк", "сбер", "sberbank", "тинькофф", "tinkoff",
        "втб", "vtb", "юmoney", "yoomoney", "bbva", "santander", "caixabank", "bulbank", "райффайзен", "raiffeisen",
        "газпромбанк", "gazprombank",
        // K94: banks' and payment apps' names that say neither «банк» nor "pay".
        "сбол", "халва", "halva", "дск", "псб", "мкб", "рсхб", "qiwi", "юникредит", "unicredit", "юмани", "эрип", "oplati", "оплати",
    )

    /** K94: how a package segment of a bank begins when it says neither "bank" nor "pay" («ru.tinkoff», «ru.sovcomcard.halva»). */
    private val PACKAGE_STARTS = listOf("tinkoff", "sovcom", "halva", "raiffeisen", "unicredit", "vtb", "qiwi", "dskdirect", "sberbank", "yoomoney", "bulbank")

    /** "pay" at the start or end of a word, except where it is part of another word. */
    private val NOT_PAY = setOf("display", "displays", "replay", "replays", "autoplay", "payload", "payloads")

    /** What the user is told when the agent reaches such an app: it opens it, the user goes on. */
    fun userMessage(): String = tr(
        "This is a banking app. Lucirion Voice does not operate it — the user takes it from here.",
        "은행 앱이에요. Lucirion Voice는 이 앱을 조작하지 않아요 — 여기서부터는 직접 해 주세요.",
    )

    /** Whether the agent must not operate or read the app [packageName] (launcher [label], when known). */
    fun isBlocked(packageName: String?, label: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase()
        if (pkg != null && KNOWN_PACKAGES.any { it.lowercase() == pkg }) return true
        if (label != null && words(label).any { it in KNOWN_LABEL_WORDS }) return true
        return looksLikeBank(packageName, label)
    }

    /**
     * The heuristic: a package segment or a label word that contains bank/банк/кошел/wallet (also Ukrainian
     * "гаманець" and Spanish "billetera"/"monedero"), starts with "banc" (banco, banca, Bancolombia), or starts or ends
     * with "pay" (PayPal, Samsung "spay", Mir Pay; not "display" or "replay").
     */
    fun looksLikeBank(packageName: String?, label: String?): Boolean {
        val segments = packageName?.lowercase()?.split('.', '_', '-').orEmpty()
        val labelWords = if (label == null) emptyList() else words(label)
        return (segments + labelWords).any { bankWord(it) } || segments.any { s -> PACKAGE_STARTS.any(s::startsWith) }
    }

    private fun bankWord(word: String): Boolean {
        if (word.isEmpty()) return false
        if (CONTAINS.any { it in word }) return true
        if (word.startsWith("banc")) return true
        if (word !in NOT_PAY && (word.startsWith("pay") || word.endsWith("pay") || word.startsWith("пэй"))) return true
        return false
    }

    private val CONTAINS = listOf("bank", "банк", "кошел", "wallet", "гаманец", "гаманець", "billetera", "monedero")

    private fun words(text: String): List<String> =
        text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /**
     * Keys the agent may still press while a blocked app is in front: they leave the app or open the system's own
     * panels, and touch nothing in it. Back is refused (it can dismiss or confirm the app's own dialogs).
     */
    private val LEAVING_KEYS = setOf("home", "recents", "notifications", "quick_settings")

    /** Whether press_key [key] only leaves the app in front (allowed in a blocked app). */
    fun keyLeavesApp(key: String?): Boolean = key in LEAVING_KEYS

    /** Tools that never act on what is on screen: opening an app or a link (allowed on request), waiting. */
    private val NOT_ON_SCREEN = setOf("open_app", "open_uri", "open_route", "wait", "list_apps")

    /**
     * The decision the executor applies before each step (GOLOS K26): whether [tool] may run while the app
     * [packageName] ([label]) is on screen. [key] is press_key's key. Every other screen tool (tap, long_press,
     * type_text, scroll, swipe, pinch, rotate, two_finger_swipe, batch, get_screen, screenshot) is refused in a
     * blocked app. An app that is not blocked allows everything here (RiskGuard still judges the step).
     */
    fun allows(tool: String, key: String?, packageName: String?, label: String?): Boolean {
        if (!isBlocked(packageName, label)) return true
        if (tool in NOT_ON_SCREEN) return true
        return tool == "press_key" && key in LEAVING_KEYS
    }
}
