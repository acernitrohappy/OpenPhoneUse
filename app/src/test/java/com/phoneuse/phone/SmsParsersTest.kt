package com.phoneuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Representative Korean card-approval and courier texts, fixed so a parser change cannot silently lose them. */
class SmsParsersTest {
    @Test fun maskCodesOnlyInCodeTexts() {
        assertEquals("[Web발신] 인증번호 [●●●●●●]를 입력해주세요", SmsParsers.maskCodes("[Web발신] 인증번호 [482913]를 입력해주세요"))
        assertEquals("Your verification code is ●●●●", SmsParsers.maskCodes("Your verification code is 7712"))
        // The title can be the context: "인증" title, bare code text.
        assertEquals("●●●●●● 입력", SmsParsers.maskCodes("482913 입력", "본인확인\n482913 입력"))
        // Amounts and ordinary numbers stay.
        assertEquals("12,500원 결제 2026년", SmsParsers.maskCodes("12,500원 결제 2026년"))
        assertEquals("주문번호 1234567", SmsParsers.maskCodes("주문번호 1234567"))
    }

    @Test fun codesInRussianUkrainianBulgarianAndSpanishAreMasked() {
        // K08: the history and notifications_recent hide these codes too.
        assertEquals("Ваш код подтверждения: ●●●●●●", SmsParsers.maskCodes("Ваш код подтверждения: 482913"))
        assertEquals("Пароль для входа ●●●●", SmsParsers.maskCodes("Пароль для входа 5521"))
        assertEquals("КОД ●●●●●", SmsParsers.maskCodes("КОД 77310"))
        assertEquals("Ваш код підтвердження ●●●●●●", SmsParsers.maskCodes("Ваш код підтвердження 123456"))
        assertEquals("Еднократна парола: ●●●●●●", SmsParsers.maskCodes("Еднократна парола: 654321"))
        assertEquals("Потвърдете с ●●●●", SmsParsers.maskCodes("Потвърдете с 9081"))
        assertEquals("Tu código de verificación es ●●●●", SmsParsers.maskCodes("Tu código de verificación es 7341"))
        assertEquals("Clave temporal ●●●●●●", SmsParsers.maskCodes("Clave temporal 100200"))
        // An ordinary message with a number stays as it is.
        assertEquals("Отгружаем 2000 мешков в пятницу?", SmsParsers.maskCodes("Отгружаем 2000 мешков в пятницу?"))
        assertEquals("Llegamos a las 1530 al puerto", SmsParsers.maskCodes("Llegamos a las 1530 al puerto"))
    }
}
