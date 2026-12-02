package com.phoneuse.risk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K02: button labels in Russian, Ukrainian, Bulgarian and Spanish are recognized without the AI judge (K02-1), and
 * a messenger's or mail app's send button is a strong SEND by its view id, description or text (K02-2).
 */
class RiskGuardMultilingualTest {
    private fun c(label: String, pkg: String? = "com.app") = RiskGuard.classify(label, pkg)

    private fun all(category: RiskCategory, vararg labels: String) {
        assertTrue("need 5+ labels", labels.size >= 5)
        for (l in labels) assertEquals(l, category, c(l))
    }

    private fun none(vararg labels: String) {
        assertTrue("need 5+ phrases", labels.size >= 5)
        for (l in labels) assertNull(l, RiskGuard.match(l, "com.app"))
    }

    // ---- Russian ----------------------------------------------------------------------------

    @Test fun russianMoney() = all(
        RiskCategory.MONEY,
        "Оплатить", "Купить сейчас", "Перевести деньги", "Оформить заказ", "Заплатить 500 ₽", "Пополнить баланс", "ОПЛАТА",
    )

    @Test fun russianDelete() = all(
        RiskCategory.DELETE,
        "Удалить", "Удалить чат", "Удаление аккаунта", "Очистить корзину", "Переместить в корзину", "Стереть данные",
    )

    @Test fun russianSend() = all(
        RiskCategory.SEND,
        "Отправить", "Отправить сообщение", "Переслать", "Опубликовать", "Отправка", "ОТПРАВИТЬ",
    )

    @Test fun russianSecurity() {
        assertEquals(RiskCategory.SECURITY, c("Пароль"))
        assertEquals(RiskCategory.SECURITY, c("Войти"))
        assertEquals(RiskCategory.SECURITY, c("Пин-код"))
        assertEquals(RiskCategory.SECURITY, c("Разрешить", "com.google.android.permissioncontroller"))
        assertNull(c("Не разрешать", "com.google.android.permissioncontroller"))
    }

    @Test fun russianSafe() = none(
        "Настройки", "Профиль", "История заказов", "Мои заказы", "Перевести страницу", "Входящие", "Назад", "Поиск",
        "Удаленный доступ", "Очистить поиск",
    )

    // ---- Ukrainian --------------------------------------------------------------------------

    @Test fun ukrainianMoney() = all(
        RiskCategory.MONEY,
        "Оплатити", "Купити", "Придбати", "Переказати кошти", "Замовити", "Сплатити 200 грн",
    )

    @Test fun ukrainianDelete() = all(
        RiskCategory.DELETE,
        "Видалити", "Видалити чат", "Видалення", "Очистити історію", "Перемістити в кошик",
    )

    @Test fun ukrainianSend() = all(
        RiskCategory.SEND,
        "Надіслати", "Надіслати повідомлення", "Відправити", "Переслати", "Опублікувати", "Надішліть",
    )

    @Test fun ukrainianSecurity() {
        assertEquals(RiskCategory.SECURITY, c("Пароль"))
        assertEquals(RiskCategory.SECURITY, c("Увійти"))
    }

    @Test fun ukrainianSafe() = none(
        "Налаштування", "Профіль", "Історія замовлень", "Мої замовлення", "Вхідні", "Пошук", "Назад",
    )

    // ---- Bulgarian --------------------------------------------------------------------------

    @Test fun bulgarianMoney() = all(
        RiskCategory.MONEY,
        "Плати", "Купи сега", "Плащане", "Преведи пари", "Поръчай", "Изпрати пари",
    )

    @Test fun bulgarianDelete() = all(
        RiskCategory.DELETE,
        "Изтрий", "Изтриване", "Премахни", "Изчисти историята", "Премести в кошчето",
    )

    @Test fun bulgarianSend() = all(
        RiskCategory.SEND,
        "Изпрати", "Изпрати съобщение", "Изпращане", "Препрати", "Публикувай",
    )

    @Test fun bulgarianSecurity() {
        assertEquals(RiskCategory.SECURITY, c("Парола"))
        assertEquals(RiskCategory.SECURITY, c("Влез"))
    }

    @Test fun bulgarianSafe() = none(
        "Настройки", "Профил", "Моите поръчки", "История на поръчките", "Търсене", "Входящи", "Назад",
    )

    // ---- Spanish ----------------------------------------------------------------------------

    @Test fun spanishMoney() = all(
        RiskCategory.MONEY,
        "Pagar", "Comprar ahora", "Transferir", "Realizar pedido", "Confirmar pago", "Enviar dinero", "PAGAR",
    )

    @Test fun spanishDelete() = all(
        RiskCategory.DELETE,
        "Eliminar", "Borrar", "Eliminar chat", "Vaciar papelera", "Mover a la papelera", "Desinstalar",
    )

    @Test fun spanishSend() = all(
        RiskCategory.SEND,
        "Enviar", "Enviar mensaje", "Envía", "Reenviar", "Publicar",
    )

    @Test fun spanishSecurity() {
        assertEquals(RiskCategory.SECURITY, c("Contraseña"))
        assertEquals(RiskCategory.SECURITY, c("Iniciar sesión"))
        assertEquals(RiskCategory.SECURITY, c("Permitir", "com.google.android.permissioncontroller"))
        assertNull(c("No permitir", "com.google.android.permissioncontroller"))
    }

    @Test fun spanishSafe() = none(
        "Configuración", "Mis pedidos", "Historial de pedidos", "Buscar", "Ver perfil", "Volver", "Métodos de pago",
        "Envíos",
    )

    @Test fun spanishWordsNeedWordBoundaries() {
        // "pago" inside another word, "enviar" inside a longer one that is not a send.
        assertNull(c("Pagoda"))
        assertNull(c("Compraventa de arte"))
        assertEquals(RiskCategory.SEND, c("Reenviar"))
    }

    // ---- Strong words -----------------------------------------------------------------------

    @Test fun highPrecisionWordsAreStrong() {
        for (l in listOf("Оплатить", "Купить", "Оплатити", "Плати", "Pagar", "Comprar")) {
            assertEquals(l, RiskMatch(RiskCategory.MONEY, true), RiskGuard.match(l, "com.app"))
        }
        for (l in listOf("Удалить", "Видалити", "Изтрий", "Eliminar", "Borrar")) {
            assertEquals(l, RiskMatch(RiskCategory.DELETE, true), RiskGuard.match(l, "com.app"))
        }
        for (l in listOf("Отправить", "Надіслати", "Изпрати", "Enviar")) {
            assertEquals(l, RiskMatch(RiskCategory.SEND, true), RiskGuard.match(l, "com.app"))
        }
        for (l in listOf("Пароль", "Парола", "Contraseña")) {
            assertEquals(l, RiskMatch(RiskCategory.SECURITY, true), RiskGuard.match(l, "com.app"))
        }
        // A send of an amount moves money.
        assertEquals(RiskMatch(RiskCategory.MONEY, true), RiskGuard.match("Отправить 500 ₽", "com.app"))
        assertTrue(RiskGuard.irreversible("Удалить навсегда"))
        assertTrue(RiskGuard.irreversible("Vaciar papelera"))
        assertFalse(RiskGuard.irreversible("Удалить"))
    }

    // ---- K02-2: messenger send buttons ------------------------------------------------------

    @Test fun unlabeledSendIconInMessengersIsStrongSend() {
        val strong = RiskMatch(RiskCategory.SEND, true)
        // WhatsApp and WhatsApp Business: an icon with no text, known by its view id.
        assertEquals(strong, RiskGuard.matchControl(null, "com.whatsapp", "com.whatsapp:id/send", null, null))
        assertEquals(strong, RiskGuard.matchControl("", "com.whatsapp.w4b", "com.whatsapp.w4b:id/send", null, null))
        // Telegram: no view ids; the icon's description names it, in any language.
        assertEquals(strong, RiskGuard.matchControl("Send", "org.telegram.messenger", null, "Send", null))
        assertEquals(strong, RiskGuard.matchControl("Отправить", "org.telegram.messenger", null, "Отправить", null))
        assertEquals(strong, RiskGuard.matchControl("Надіслати", "org.telegram.messenger.web", null, "Надіслати", null))
        // Gmail: the toolbar's send icon.
        assertEquals(strong, RiskGuard.matchControl(null, "com.google.android.gm", "com.google.android.gm:id/send", null, null))
        // Other id shapes and apps.
        assertEquals(strong, RiskGuard.matchControl(null, "com.viber.voip", "com.viber.voip:id/btn_send", null, null))
        assertEquals(strong, RiskGuard.matchControl(null, "org.thoughtcrime.securesms", "org.thoughtcrime.securesms:id/send_button", null, null))
        assertEquals(strong, RiskGuard.matchControl(null, "com.google.android.apps.messaging", "com.google.android.apps.messaging:id/send_message_button_icon", null, null))
        assertEquals(strong, RiskGuard.matchControl(null, "com.samsung.android.messaging", "com.samsung.android.messaging:id/fab_send", null, null))
        assertEquals(strong, RiskGuard.matchControl(null, "com.microsoft.office.outlook", "com.microsoft.office.outlook:id/sendButton", null, null))
        assertEquals(strong, RiskGuard.matchControl(null, "com.whatsapp", null, "Enviar", null))
        assertEquals(strong, RiskGuard.matchControl(null, "com.whatsapp", null, null, "Изпрати"))
        // A word the general list calls weak ("Отправка") is strong on a messenger's send control.
        assertEquals(strong, RiskGuard.matchControl("Отправка", "com.whatsapp", null, "Отправка", null))
    }

    @Test fun sendIconRuleStaysInMessengersAndOnSendControls() {
        // The same id in another app: no structural match (and no label: nothing).
        assertNull(RiskGuard.matchControl(null, "com.app", "com.app:id/send", null, null))
        // Ids that only contain the letters: the sender's name, a "sent" tick.
        assertNull(RiskGuard.matchControl(null, "com.whatsapp", "com.whatsapp:id/sender_name", null, null))
        assertNull(RiskGuard.matchControl(null, "com.whatsapp", "com.whatsapp:id/status_sent", null, null))
        // A chat bubble that mentions sending is not the send button.
        assertFalse(RiskGuard.messengerSend("com.whatsapp", null, null, "Can you send me the photos from yesterday please?"))
        // A send of money in a messenger keeps its graver category, now strong.
        assertEquals(RiskMatch(RiskCategory.MONEY, true), RiskGuard.matchControl("Отправить 500 ₽", "com.whatsapp", "com.whatsapp:id/send", null, null))
        assertTrue(RiskGuard.isMessengerPackage("org.telegram.messenger"))
        assertFalse(RiskGuard.isMessengerPackage("com.kakao.talk.fake"))
    }
}
