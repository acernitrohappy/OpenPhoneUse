package com.phoneuse.privacy

import com.phoneuse.screen.CompressedScreen

/**
 * GOLOS K80: a screen that shows a secret: a password field (flagged by the app, or named as a password, PIN or code
 * field), or text that reads as a one-time code ("Код: 123456", "123456 is your verification code"). Such a screen
 * never goes to the owner's computer, trusted or not. The rule errs on the side of keeping: a false match only means
 * the screen was not sent and the user does that step. (A FLAG_SECURE window is kept from every model already: its
 * capture fails, ToolExecutor.checkedScreen.)
 */
object SecretScreen {
    /** The name of a secret field (its hint, description, id or text), as AgentLoop and ToolExecutor know them. */
    private val SECRET_FIELD = Regex(
        """(?iu)(?<![a-z])(otp|totp|2fa|pin|passcode|password|passwd|pwd|cvc|cvv)(?![a-z])|(?<![a-z])(?<!(?:zip|post|postal|promo|country|area)[ _-])code(?![a-z])|парол|пин-?код|(?<![а-яё])код(?![а-яё])|одноразов|contraseña|código|비밀\s*번호|암호(?!화)|패스워드|인증""",
    )

    /** A code word near a 4–8 digit number, either way round. */
    private val ONE_TIME_CODE = Regex(
        """(?iu)(?:(?<![a-zа-яё])(?:код|code|código|otp|пароль|password|parol|pin|verification|подтвержд[а-яё]*|인증번호)(?![a-zа-яё])[^\d\n]{0,30}(?<!\d|\d[.,])\d{4,8}(?!\d|[.,]\d)""" +
            """|(?<!\d|\d[.,])\d{4,8}(?!\d|[.,]\d)[^\d\n]{0,25}(?<![a-zа-яё])(?:код|code|código|otp)(?![a-zа-яё]))""",
    )

    /** GOLOS K86: whether a field so named ([names]: its hint, description, id or text) is a password's, PIN's or code's. */
    fun secretField(vararg names: String?): Boolean = names.any { it != null && SECRET_FIELD.containsMatchIn(it) }

    /** GOLOS K86: whether [text] reads as a one-time code («Код: 123456»). */
    fun code(text: String): Boolean = ONE_TIME_CODE.containsMatchIn(text) || secretText(text)

    // ---- GOLOS K94: codes with spaces and dashes, cards, CVV, and a caption with its code beside it ----------------

    /** Codes that are no secret: a discount, a city, a country, a parcel, an entrance, a QR. */
    internal val PLAIN_CODE = Regex(
        """(?iu)(?:промо|штрих|qr|кьюар|почтовый|post(?:al)?|zip|promo|coupon|discount|country|area|city|region|bar|qr|product|item|invite|invitation|referral|source|dial|voucher|gift)[\s_-]*(?:код[а-я]*|code)|""" +
            """код[а-я]*\s+(?:город|стран|регион|товар|купон|приглаш|домофон|подъезд|скидк|промо|област|издели|заказ|отслеж|предложен|организац)[а-я]*|código\s+(?:postal|promocional|de\s+(?:descuento|área|pa[ií]s))""",
    )

    private const val WORD =
        """(?<![a-zа-яёіїє])(?:код|code|código|otp|пароль|password|parol|парола|pin|verification|подтвержд[а-яё]*|підтвердж[а-яіїє]*|потвържд[а-я]*|인증번호)(?![a-zа-яёіїє])"""

    /** A code as it is written: «482913», «482 913», «48-29-13», «4829 1300», «4 8 2 9 1 3». */
    private const val CODE = """\d{4,8}|\d{3}[ -]\d{3}|\d{2}[ -]\d{2}[ -]\d{2}|\d{4}[ -]\d{4}|\d(?:[ -]\d){3,7}"""

    /** Not a part of a longer number (a phone's, an order's), and not a sum. */
    private const val START = """(?<![\d+])(?<!\d[ .,:/-])"""
    private const val END = """(?![ .,:/-]?\d)(?!\s*(?:[₽$€₴£¥₩₸%]|руб|р(?![а-яё])|грн|лв|bgn|eur|usd|cop|byn|br(?![a-z])|zł|원))"""

    private val AFTER_WORD = Regex("(?iu)$WORD([^\\d\\n]{0,30})$START($CODE)$END")
    private val BEFORE_WORD = Regex("(?iu)$START($CODE)$END[^\\d\\n]{0,40}$WORD")
    private val NOT_TO_SHARE = Regex(
        "(?iu)(?:$START(?:$CODE)$END[^\\d\\n]{0,40}(?:никому|нікому|на никого|do not share|don['’]t share)|" +
            "(?:никому|нікому|do not share|don['’]t share)[^\\d\\n]{0,40}$START(?:$CODE)$END)",
    )
    private val BARE_CODE = Regex("(?iu)(?:[a-z]{1,3}-)?($CODE)")
    private val DATE = Regex("""(\d{2})[ -](\d{2})[ -]\d{2}""")

    private const val CVV_WORD = """(?<![a-zа-яё])(?:cvv|cvc|cvn|cvv2|cvc2|цвв|цвц)(?![a-zа-яё\d])"""
    private val CVV = Regex("(?iu)$CVV_WORD[^\\d\\n]{0,12}(?<!\\d)\\d{3,4}(?!\\d)")
    private val CVV_CAPTION = Regex("(?iu)$CVV_WORD")
    private val CVV_VALUE = Regex("""\d{3,4}""")

    /** A password written out: «Пароль: qwerty12», never «Пароль: не менее 8 символов». */
    private val PASSWORD_TEXT = Regex("""(?iu)(?:пароль|password|парола|contraseña)\s*[:=]\s*(?=\S*\d)(?=\S*\p{L})\S{6,}""")
    private val CARD = Regex("""(?<![\d+])(?<!\d[-])(?:\d{4}[ -]\d{4}[ -]\d{4}[ -]\d{4}|3[47]\d{2}[ -]\d{6}[ -]\d{5}|\d{15,19})(?!\d)""")
    private val CAPTION = Regex("(?iu)$WORD")
    private const val CAPTION_CHARS = 120

    private fun plain(s: String): String = s.replace(Regex("[\\s\\u00A0\\u2009\\u202F]+"), " ").replace(Regex("[\\u2010-\\u2012]"), "-").trim()

    /** A bank card's number: its length, its first digit and its check digit (Luhn); never an IMEI, a barcode or a parcel's. */
    private fun card(number: String): Boolean {
        val d = number.filter(Char::isDigit)
        if (if (d.length == 15) !(d.startsWith("34") || d.startsWith("37")) else d.length !in 16..19 || d[0] !in '2'..'6') return false
        var sum = 0
        d.reversed().forEachIndexed { i, c ->
            val v = (c - '0') * if (i % 2 == 1) 2 else 1
            sum += if (v > 9) v - 9 else v
        }
        return sum % 10 == 0
    }

    private fun date(s: String): Boolean = DATE.matchEntire(s)?.let { m -> m.groupValues[1].toInt() in 1..31 && m.groupValues[2].toInt() in 1..12 } == true

    /** Whether one text shows a secret by itself. */
    private fun secretText(raw: String): Boolean {
        val s = plain(raw)
        if (s.none(Char::isDigit)) return false
        if (CVV.containsMatchIn(s) || PASSWORD_TEXT.containsMatchIn(s) || NOT_TO_SHARE.containsMatchIn(s) || CARD.findAll(s).any { card(it.value) }) return true
        if (ONE_TIME_CODE.containsMatchIn(s)) return true
        val t = PLAIN_CODE.replace(s, " ")
        return AFTER_WORD.findAll(t).any { m -> !(date(m.groupValues[2]) && m.groupValues[1].any(Char::isLetter)) } ||
            BEFORE_WORD.findAll(t).any { !date(it.groupValues[1]) }
    }

    /** Whether elements next to each other show one together: a caption and its code, the boxes of a code, a card in four parts. */
    private fun together(texts: List<String>): Boolean {
        val bare = texts.map { t -> BARE_CODE.matchEntire(t)?.let { !date(it.groupValues[1]) } == true }
        val digit = texts.map { it.length == 1 && it[0].isDigit() }
        for ((i, t) in texts.withIndex()) {
            if (i + 4 <= texts.size && texts.subList(i, i + 4).let { four -> four.all { it.length == 4 && it.all(Char::isDigit) } && card(four.joinToString("")) }) return true
            if (t.length > CAPTION_CHARS) continue
            val near = (i - 1..i + 2).filter { it != i && it in texts.indices }
            if (CVV_CAPTION.containsMatchIn(t) && near.any { CVV_VALUE.matches(texts[it]) }) return true
            if (!CAPTION.containsMatchIn(PLAIN_CODE.replace(t, " "))) continue
            if (near.any { bare[it] }) return true
            if ((i + 1..i + 3).any { from -> from + 4 <= texts.size && (from until from + 4).all { digit[it] } }) return true
        }
        return false
    }

    fun shows(screen: CompressedScreen): Boolean {
        for (n in screen.elements.values) {
            if (n.password) return true
            if (n.editable && listOfNotNull(n.hint, n.contentDescription, n.viewId?.substringAfterLast('/'), n.text).any { SECRET_FIELD.containsMatchIn(it) }) return true
        }
        if (ONE_TIME_CODE.containsMatchIn(screen.text)) return true
        val each = screen.elements.map { (i, n) -> listOfNotNull(screen.fullLabels[i], n.text, n.contentDescription).filter { it.isNotBlank() }.distinct() }
        return each.any { names -> names.any(::secretText) } || together(each.mapNotNull { it.firstOrNull()?.let(::plain) })
    }
}
