package com.phoneuse.voice

import java.text.Normalizer
import java.util.Locale

/** A spoken answer to a confirmation question. */
enum class ConfirmAnswer {
    YES,
    NO,

    /** Cancel the whole task, not only this step. */
    STOP,

    /** Not understood, silence or a recognition error. */
    UNKNOWN,
}

/**
 * Reads a spoken answer to "Confirm? Say yes, no or stop" in Russian, Ukrainian, Bulgarian, Spanish or English.
 * Plain JVM code: no Android.
 *
 * Safety first, in this order: any stop word means [ConfirmAnswer.STOP]; any negation means [ConfirmAnswer.NO]
 * ("нет, не отправляй", "не да", "да нет"); [ConfirmAnswer.YES] only when every word is a yes word or a polite
 * filler ("да, отправляй пожалуйста"), so "так себе" or "да, но Маше" are not taken as consent. Case, accents
 * and punctuation are ignored.
 */
object ConfirmAnswerParser {
    /** Longer utterances are not a plain answer. */
    const val MAX_WORDS = 8

    private val STOP_WORDS = words(
        // ru
        "стоп", "отмена", "отмени", "отменить", "отменяй", "хватит", "прекрати", "остановись", "останови",
        // uk
        "стій", "стоп", "скасуй", "скасувати", "відміна", "відмінити", "досить", "зупинись",
        // bg
        "спри", "спрете", "отказ", "откажи", "стига",
        // es
        "para", "detente", "cancela", "cancelar", "basta", "alto",
        // en
        "stop", "cancel", "abort", "halt",
    )

    private val NEGATIONS = words(
        // ru / bg / uk
        "нет", "не", "неа", "нельзя", "ні", "нi", "недей", "немој",
        // es / en
        "no", "nope", "not", "dont", "never", "nah",
    )

    private val YES_WORDS = words(
        // ru
        "да", "ага", "угу", "подтверждаю", "подтвердить", "отправляй", "отправь", "отправить", "так", "точно",
        "давай", "давайте", "конечно", "хорошо", "ладно", "верно", "ок", "окей", "звони", "позвони", "делай",
        // uk
        "так", "підтверджую", "надсилай", "надішли", "авжеж", "звісно", "добре", "гаразд",
        // bg
        "да", "потвърждавам", "изпрати", "изпращай", "добре", "разбира", "давай",
        // es
        "sí", "si", "claro", "confirmo", "envía", "envialo", "envíalo", "vale", "dale", "adelante", "hazlo",
        // en
        "yes", "yeah", "yep", "yup", "ok", "okay", "sure", "confirm", "confirmed", "send", "go", "do",
    )

    /** Words that may go with a yes without changing it. */
    private val FILLERS = words(
        "пожалуйста", "ну", "уже", "же", "будь", "ласка", "моля", "се", "por", "favor", "please", "it", "ahead",
        "now", "сейчас", "зараз", "сега", "ya",
    )

    fun parse(text: String?): ConfirmAnswer {
        val tokens = tokens(text ?: return ConfirmAnswer.UNKNOWN)
        if (tokens.isEmpty()) return ConfirmAnswer.UNKNOWN
        return when {
            tokens.any { it in STOP_WORDS } -> ConfirmAnswer.STOP
            tokens.any { it in NEGATIONS } -> ConfirmAnswer.NO
            tokens.size <= MAX_WORDS && tokens.any { it in YES_WORDS } && tokens.all { it in YES_WORDS || it in FILLERS } ->
                ConfirmAnswer.YES
            else -> ConfirmAnswer.UNKNOWN
        }
    }

    /** Lower case, no accents or apostrophes ("don't" is "dont"), split on everything that is not a letter or digit. */
    fun tokens(text: String): List<String> =
        normalize(text).split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() }

    private fun normalize(text: String): String {
        val lower = text.lowercase(Locale.ROOT).replace(Regex("""['’ʼ`]"""), "")
        // Accents go the same way for the word lists and the input: "sí" is "si", "ё" is "е", "й" is "и".
        return Normalizer.normalize(Normalizer.normalize(lower, Normalizer.Form.NFD).replace(Regex("""\p{Mn}+"""), ""), Normalizer.Form.NFC)
    }

    private fun words(vararg w: String): Set<String> = w.flatMap { tokens(it) }.toSet()
}
