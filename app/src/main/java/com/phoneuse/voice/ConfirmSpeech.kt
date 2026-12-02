package com.phoneuse.voice

import com.phoneuse.risk.RiskCategory
import com.phoneuse.ui.chat.ConfirmSubject
import com.phoneuse.ui.chat.confirmSubject
import java.util.Locale

/**
 * The languages a confirmation is spoken and heard in; any other system language falls back to [EN].
 * The app's own text is English or Korean only ([com.phoneuse.i18n.tr]), so the spoken lines live here.
 */
enum class SpeechLang(val code: String, private val defaultTag: String) {
    RU("ru", "ru-RU"), UK("uk", "uk-UA"), BG("bg", "bg-BG"), ES("es", "es-ES"), EN("en", "en-US");

    /** The recognition and speech tag: the device's own region when it speaks this language (es-CO), else the default. */
    fun tag(device: Locale): String = if (device.language == code && device.country.isNotEmpty()) device.toLanguageTag() else defaultTag

    fun locale(device: Locale): Locale = Locale.forLanguageTag(tag(device))

    companion object {
        /** The device language when it is one of ours, else English. */
        fun of(device: Locale): SpeechLang = entries.firstOrNull { it.code == device.language } ?: EN
    }
}

/** What the assistant says before it listens for "yes", "no" or "stop". Pure. */
object ConfirmSpeech {
    /** A longer text is cut here (at a word) and followed by "the text is long". */
    const val MAX_TEXT_CHARS = 300

    private class Words(
        val sms: String, val call: String, val alarm: String, val timer: String, val contact: String,
        val trash: (Int) -> String,
        val money: String, val security: String, val delete: String, val send: String, val change: String,
        val to: String, val text: String, val long: String, val question: String, val again: String,
        val yes: String, val no: String, val stop: String,
    )

    private val WORDS = mapOf(
        SpeechLang.RU to Words(
            sms = "Отправить сообщение", call = "Позвонить", alarm = "Поставить будильник", timer = "Запустить таймер",
            contact = "Сохранить контакт", trash = { "Переместить в корзину файлов: $it" },
            money = "Действие ведёт к оплате", security = "Действие с аккаунтом или разрешениями", delete = "Удаление",
            send = "Отправка", change = "Изменение настроек телефона",
            to = "Кому", text = "Текст", long = "Текст длинный.",
            question = "Подтверждаете? Скажите да, нет или стоп.", again = "Не расслышал.",
            yes = "Хорошо, выполняю.", no = "Не выполняю.", stop = "Останавливаю задачу.",
        ),
        SpeechLang.UK to Words(
            sms = "Надіслати повідомлення", call = "Зателефонувати", alarm = "Поставити будильник", timer = "Запустити таймер",
            contact = "Зберегти контакт", trash = { "Перемістити в кошик файлів: $it" },
            money = "Дія веде до оплати", security = "Дія з акаунтом або дозволами", delete = "Видалення",
            send = "Надсилання", change = "Зміна налаштувань телефону",
            to = "Кому", text = "Текст", long = "Текст довгий.",
            question = "Підтверджуєте? Скажіть так, ні або стоп.", again = "Не почув.",
            yes = "Добре, виконую.", no = "Не виконую.", stop = "Зупиняю завдання.",
        ),
        SpeechLang.BG to Words(
            sms = "Изпращане на съобщение", call = "Обаждане", alarm = "Задаване на аларма", timer = "Пускане на таймер",
            contact = "Запазване на контакт", trash = { "Преместване в кошчето на файлове: $it" },
            money = "Действието води до плащане", security = "Действие с акаунт или разрешения", delete = "Изтриване",
            send = "Изпращане", change = "Промяна на настройките на телефона",
            to = "До", text = "Текст", long = "Текстът е дълъг.",
            question = "Потвърждавате ли? Кажете да, не или спри.", again = "Не чух.",
            yes = "Добре, изпълнявам.", no = "Няма да изпълня.", stop = "Спирам задачата.",
        ),
        SpeechLang.ES to Words(
            sms = "Enviar un mensaje", call = "Llamar", alarm = "Poner una alarma", timer = "Iniciar un temporizador",
            contact = "Guardar un contacto", trash = { "Mover a la papelera archivos: $it" },
            money = "Esta acción lleva a un pago", security = "Acción con la cuenta o los permisos", delete = "Eliminar",
            send = "Enviar", change = "Cambiar un ajuste del teléfono",
            to = "Para", text = "Texto", long = "El texto es largo.",
            question = "¿Confirma? Diga sí, no o para.", again = "No le entendí.",
            yes = "Bien, lo hago.", no = "No lo hago.", stop = "Detengo la tarea.",
        ),
        SpeechLang.EN to Words(
            sms = "Send a text message", call = "Call", alarm = "Set an alarm", timer = "Start a timer",
            contact = "Save a contact", trash = { "Move files to the trash: $it" },
            money = "This leads to a payment", security = "This affects your account or permissions", delete = "Delete",
            send = "Send", change = "Change a phone setting",
            to = "To", text = "Text", long = "The text is long.",
            question = "Do you confirm? Say yes, no or stop.", again = "I didn't catch that.",
            yes = "OK, doing it.", no = "Not doing it.", stop = "Stopping the task.",
        ),
    )

    private fun w(lang: SpeechLang) = WORDS.getValue(lang)

    /** The whole prompt: the action, who it goes to, the text, then the question. */
    fun prompt(category: RiskCategory, summary: String, lang: SpeechLang): String {
        val w = w(lang)
        val s = confirmSubject(category, summary)
        val action = when (s.kind) {
            ConfirmSubject.Kind.SMS -> w.sms
            ConfirmSubject.Kind.CALL -> w.call
            ConfirmSubject.Kind.ALARM -> w.alarm
            ConfirmSubject.Kind.TIMER -> w.timer
            ConfirmSubject.Kind.CONTACT -> w.contact
            ConfirmSubject.Kind.TRASH -> w.trash(s.count)
            ConfirmSubject.Kind.OTHER -> when (category) {
                RiskCategory.MONEY -> w.money
                RiskCategory.SECURITY -> w.security
                RiskCategory.DELETE -> w.delete
                RiskCategory.SEND -> w.send
                RiskCategory.CHANGE -> w.change
            }
        }
        val parts = mutableListOf(sentence(action))
        s.recipient?.takeIf { it.isNotBlank() }?.let { parts += sentence("${w.to}: ${speakableNumbers(it)}") }
        if (s.details.isNotEmpty()) parts += sentence(speakableNumbers(s.details.joinToString(", ")))
        s.text?.takeIf { it.isNotBlank() }?.let { text ->
            val (shown, cut) = clip(text.trim())
            parts += sentence("${w.text}: $shown")
            if (cut) parts += w.long
        }
        parts += w.question
        return parts.joinToString(" ")
    }

    /** Said once when the answer was not understood. */
    fun repeat(lang: SpeechLang): String = "${w(lang).again} ${w(lang).question}"

    /** Said after a spoken answer, so the user hears what happens. */
    fun outcome(answer: ConfirmAnswer, lang: SpeechLang): String = when (answer) {
        ConfirmAnswer.YES -> w(lang).yes
        ConfirmAnswer.STOP -> w(lang).stop
        ConfirmAnswer.NO, ConfirmAnswer.UNKNOWN -> w(lang).no
    }

    /** At most [MAX_TEXT_CHARS], cut at a space when one is near; true when something was cut. */
    fun clip(text: String): Pair<String, Boolean> {
        if (text.length <= MAX_TEXT_CHARS) return text to false
        val head = text.take(MAX_TEXT_CHARS)
        val space = head.lastIndexOf(' ')
        val cut = if (space >= MAX_TEXT_CHARS * 2 / 3) head.substring(0, space) else head
        return "${cut.trimEnd()}…" to true
    }

    private val PHONE = Regex("""\+?\d[\d\s().-]{5,}\d""")

    /** Phone numbers read digit by digit ("+7 9 1 6 …"), not as one huge number. */
    fun speakableNumbers(text: String): String = PHONE.replace(text) { m ->
        val digits = m.value.filter { it.isDigit() }
        if (digits.length < 7) m.value else (if (m.value.startsWith("+")) "+" else "") + digits.toList().joinToString(" ")
    }

    private fun sentence(s: String): String {
        val t = s.trim()
        return if (t.isEmpty() || t.last() in ".!?…") t else "$t."
    }
}
