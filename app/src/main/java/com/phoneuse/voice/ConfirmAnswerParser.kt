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
 * and punctuation are ignored, but for a question mark: a question is no consent.
 *
 * GOLOS K89 (audit finding S6): only an explicit yes counts: «да», «отправляй», «отправь», «подтверждаю», «конечно» and
 * their like in the other languages. «Так», «ладно», «хорошо», «точно», «угу», «ага», «ок» are said while thinking or to
 * someone else in the room: UNKNOWN, and the question is asked again. «Так» is the Ukrainian yes, so it counts only
 * while the question is asked in Ukrainian. K94: beside a plain «да» they change nothing («да, хорошо», «ну да»).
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
        // ko
        "그만", "취소", "취소해", "중지", "멈춰",
    )

    private val NEGATIONS = words(
        // ru / bg / uk
        "нет", "не", "неа", "нельзя", "ні", "нi", "недей", "немој",
        // es / en
        "no", "nope", "not", "dont", "never", "nah",
        // ko
        "아니", "아니요", "아니오", "아뇨", "안", "안돼", "안돼요", "하지", "하지마", "하지마세요", "보내지", "말고",
    )

    private val YES_WORDS = words(
        // ru
        "да", "подтверждаю", "отправляй", "отправляйте", "отправь", "отправьте", "конечно",
        // uk
        "підтверджую", "надсилай", "надішли", "звісно", "авжеж",
        // bg
        "потвърждавам", "изпрати", "изпращай",
        // es
        "sí", "confirmo", "envía", "envialo",
        // en
        "yes", "confirm", "send",
        // ko
        "네", "예", "보내", "보내줘", "보내주세요", "확인", "물론", "물론이죠",
    )

    /** Yes in this language only: in another one the same word is a filler. */
    private val YES_IN = mapOf(SpeechLang.UK to words("так"))

    /** A yes of several words. */
    private val YES_PHRASES = listOf("разбира се", "por supuesto", "of course", "claro que si").map { tokens(it) }

    /** Words that may go with a yes without changing it. */
    private val FILLERS = words(
        "пожалуйста", "будь", "ласка", "моля", "por", "favor", "please", "it", "now", "сейчас", "зараз", "сега", "ya",
    )

    /** K94: the bare yes. Only beside it do the words of [SOFT] go along («да, хорошо», «ага, да»); alone they are none. */
    private val PLAIN_YES = words("да", "yes", "sí", "네", "예")
    private val SOFT = words("хорошо", "ага", "угу", "ок", "окей", "верно", "точно", "правильно", "добре", "ok", "okay")

    /** «Ну да» is a yes, «да ну» is a refusal: only as the first word. */
    private val LEAD = words("ну")

    /** [lang]: the language the question was asked in, when known. */
    fun parse(text: String?, lang: SpeechLang? = null): ConfirmAnswer {
        val tokens = tokens(text ?: return ConfirmAnswer.UNKNOWN)
        val yes = YES_WORDS + YES_IN[lang].orEmpty()
        if (tokens.isEmpty()) return ConfirmAnswer.UNKNOWN
        return when {
            tokens.any { it in STOP_WORDS } -> ConfirmAnswer.STOP
            tokens.any { it in NEGATIONS } -> ConfirmAnswer.NO
            tokens.size > MAX_WORDS || text.any { it == '?' || it == '¿' || it == '？' } -> ConfirmAnswer.UNKNOWN
            else -> {
                // The phrases first («разбира се»), then every word left must be a yes or a filler.
                val bare = tokens.any { it in PLAIN_YES || it in YES_IN[lang].orEmpty() }
                val said = if (!bare) tokens else (if (tokens.first() in LEAD) tokens.drop(1) else tokens).filter { it !in SOFT || it in yes }
                val rest = YES_PHRASES.fold(said) { left, p -> without(left, p) }
                val consent = rest.size < said.size || rest.any { it in yes }
                if (consent && rest.all { it in yes || it in FILLERS }) ConfirmAnswer.YES else ConfirmAnswer.UNKNOWN
            }
        }
    }

    /**
     * GOLOS K89 (S6): what a listening cut short (a recognition error, the microphone or the audio focus taken away) may
     * answer: a refusal or a stop heard by then stands, a consent never does ("да…" may have gone on as "да нет").
     */
    fun fromInterrupted(partial: String?): String? =
        partial?.takeIf { parse(it).let { a -> a == ConfirmAnswer.NO || a == ConfirmAnswer.STOP } }

    private fun without(tokens: List<String>, phrase: List<String>): List<String> {
        val at = tokens.windowed(phrase.size).indexOf(phrase)
        return if (at < 0) tokens else tokens.take(at) + tokens.drop(at + phrase.size)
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
