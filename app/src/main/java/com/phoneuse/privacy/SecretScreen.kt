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
    fun code(text: String): Boolean = ONE_TIME_CODE.containsMatchIn(text)

    fun shows(screen: CompressedScreen): Boolean {
        for (n in screen.elements.values) {
            if (n.password) return true
            if (n.editable && listOfNotNull(n.hint, n.contentDescription, n.viewId?.substringAfterLast('/'), n.text).any { SECRET_FIELD.containsMatchIn(it) }) return true
        }
        return ONE_TIME_CODE.containsMatchIn(screen.text)
    }
}
