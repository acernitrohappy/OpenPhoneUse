package com.phoneuse.agent

import com.phoneuse.agent.intent.Spoken
import com.phoneuse.i18n.tr

/**
 * GOLOS K93: «повтори», «повтори что ты сказал»: the answer said last, once more, without the model. Kept in memory only and
 * for [TTL_MS]. The runner gives it as it gives a journal answer (the conversation reads as third-party and stays on
 * the phone: the words may be somebody's message) and never on a locked phone.
 */
object LastAnswer {
    private class Said(val text: String, val at: Long)

    @Volatile private var last: Said? = null

    /** The clock (tests set their own). */
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    fun said(answer: String?) {
        if (!answer.isNullOrBlank() && answer != nothing()) last = Said(answer, clock())
    }

    fun clear() {
        last = null
    }

    private val AGAIN = Regex(
        "^(?:скажи\\s+(?:это\\s+)?(?:еще\\s+раз|снова|громче\\s+еще\\s+раз))$|^повтори(?:те)?(?:\\s+(?:мне|еще\\s+раз|снова|это|все|последнее|свой\\s+ответ|ответ|громче|что\\s+(?:ты\\s+)?(?:сейчас\\s+)?(?:сказал[а]?|говорил[а]?|ответил[а]?)))*$|" +
            "^(?:что|чего|как)\\s+(?:ты\\s+)?(?:сейчас\\s+)?(?:сказал[а]?|говоришь)$|^(?:еще\\s+раз|не\\s+расслышал[а]?(?:\\s+повтори)?|(?:say|repeat)\\s+(?:that|it)(?:\\s+again)?|repeat)$",
    )

    /** K103: «чего-чего? повтори помедленнее»: once more, and slower from now on. */
    private val SLOWER = Regex("\\s+(?:чуть\\s+|только\\s+|и\\s+)?(?:по)?медленнее?й?$")
    private val MORE = Regex("(?<![а-я])(?:раз(?:ок|очек|ик)|разок)(?![а-я])")
    private val WHAT = Regex("^(?:(?:чего|что|как)(?:[- ](?:чего|что|как))?\\s+)(?=повтори|скажи|еще)")
    private val LAST = Regex("^(еще\\s+раз|снова)\\s+(скажи|повтори)$")

    private fun plain(text: String): String = Spoken.core(text).lowercase().replace('ё', 'е').replace(Regex("[«»\"“”„!?.,…]"), " ").replace(MORE, "раз").replace(Regex("\\s+"), " ").trim()
        .replace(WHAT, "").replace(LAST, "$2 $1")

    /** Whether [text] asks to say the last answer again. */
    fun asked(text: String): Boolean = plain(text).let { t -> AGAIN.matches(t) || SLOWER.containsMatchIn(t) && AGAIN.matches(SLOWER.replace(t, "")) && !t.startsWith("что") }

    private fun nothing() = tr("I have not said anything yet.", "아직 말한 것이 없어요.")

    /** The answer to [text] when it asks for a repeat, or null: not a repeat. */
    fun reply(text: String): String? {
        if (!asked(text)) return null
        if (SLOWER.containsMatchIn(plain(text))) com.phoneuse.voice.SpeechPace.move(-1)
        return last?.takeIf { clock() - it.at <= TTL_MS }?.text ?: nothing()
    }

    const val TTL_MS = 30 * 60_000L
}
