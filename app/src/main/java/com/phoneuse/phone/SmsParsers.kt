package com.phoneuse.phone

/**
 * One-time codes in notification and SMS text: [maskCodes] hides them on the phone before anything is stored or
 * reaches the model. Reading what a notification means is the model's job (com.phoneuse.understand).
 */
object SmsParsers {
    // ---- verification codes ----------------------------------------------------------------------

    // Korean and English as before; then, in any case, Russian, Ukrainian and Bulgarian (код, пароль/парола,
    // подтвержд-/підтвердж-/потвърд-, верифик-/верифік-) and Spanish (código, clave, verificación, contraseña).
    private val CODE_CONTEXT = Regex(
        "인증\\s*번호|인증\\s*코드|확인\\s*번호|본인\\s*확인|보안\\s*코드|OTP|[Vv]erification|[Cc]ode|코드|" +
            "(?iu:код|парол|подтвержд|підтвердж|потвърд|верифик|верифік|c[oó]digo|clave|verificaci[oó]n|contrase[nñ]a)",
    )
    private val CODE = Regex("""(?<![\d,])\d{4,8}(?![\d,원])""")

    /** True for a one-time code text (인증번호, OTP...). */
    fun isVerification(text: String): Boolean = CODE_CONTEXT.containsMatchIn(text)

    /** In a one-time code text ([context] decides, e.g. title and text together), every 4–8 digit code becomes "●●●●●●"; other texts come back unchanged. */
    fun maskCodes(text: String, context: String = text): String =
        if (!isVerification(context)) text else CODE.replace(text) { "●".repeat(it.value.length) }
}
