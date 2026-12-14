package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem

/**
 * GOLOS K70: a false refusal of the model. From Dima's phone (0.6.16–0.6.18, «На телефоне · gemma»): «зайди в
 * инстаграм и поставь лайки» was answered «у меня нет доступа к вашему личному аккаунту Instagram… я не могу выполнять
 * действия внутри приложений», and the next request got «как я уже объяснил ранее» from the same refusal kept in the
 * conversation. Neither is true: GOLOS operates the apps through the accessibility service, on screens that are already
 * signed in as the owner.
 *
 * Three parts: [isFalse] tells such words (Russian, English, Korean), AgentLoop gives the model [REMINDER] once
 * instead of showing them (as K56 does for a broken call) when the model has made no tool call yet, and [history]
 * keeps an earlier such reply out of the next task's input ([HISTORY_MARK] in its place). Safety refusals (a banking
 * app, a password, a payment card) are not matched: they name their rule, not a lack of access.
 */
object FalseRefusal {

    /**
     * «нет доступа к вашему аккаунту», «не имею доступа к вашему Instagram», «не могу выполнять действия внутри
     * приложений», «не могу поставить лайк», «I don't have access to your account», «I can't interact with apps».
     */
    private val PATTERNS = listOf(
        // Russian: no access to the user's account, profile, apps or phone.
        Regex(
            "(?:нет|не\\s+имею|не\\s+имеет|отсутствует)\\s+(?:прямого\\s+|никакого\\s+)?доступ[а-я]*\\s+(?:к\\s+|ко\\s+)?" +
                "(?:(?:вашему|вашим|вашей|ваш|твоему|твоим|твоей|твой|личному|личным|вашим\\s+личным|вашему\\s+личному|чужим|чужому)\\s+)*" +
                "(?:аккаунт|учетн|учётн|профил|страниц|приложени|телефон|устройств|инстаграм|instagram|соцсет|социальн)",
        ),
        // Russian: cannot act inside apps or with the user's accounts.
        Regex(
            "не\\s+(?:могу|умею|способен|способна|в\\s+состоянии)\\s+(?:напрямую\\s+)?(?:выполнять|совершать|делать|производить)\\s+" +
                "(?:какие-либо\\s+|никаких\\s+)?действи[яй]\\s+(?:внутри|в)\\s+(?:сторонних\\s+|других\\s+)?приложени",
        ),
        Regex("не\\s+(?:могу|умею)\\s+(?:напрямую\\s+)?(?:взаимодействовать|работать)\\s+с\\s+(?:вашими?|твоими?)\\s+(?:аккаунт|учетн|учётн|приложени|соцсет)"),
        Regex("не\\s+(?:могу|умею)\\s+(?:за\\s+вас\\s+|от\\s+вашего\\s+имени\\s+)?(?:ставить|поставить|нажимать|нажать)\\s+(?:лайк|реакци|«?нравится)"),
        Regex("не\\s+(?:могу|умею)\\s+(?:войти|заходить|зайти)\\s+в\\s+(?:ваш|твой)\\s+(?:аккаунт|профил|инстаграм|instagram)"),
        Regex("(?:как\\s+(?:языковая\\s+модель|ии|искусственный\\s+интеллект)|я\\s+(?:всего\\s+лишь\\s+)?(?:языковая\\s+модель|текстовая\\s+модель))[^.]{0,60}не\\s+(?:могу|имею)"),
        // English.
        Regex("(?:i\\s+)?(?:don't|do\\s+not|don’t)\\s+have\\s+(?:direct\\s+)?access\\s+to\\s+(?:your\\s+)?(?:personal\\s+)?(?:account|instagram|profile|apps?|phone|device|social)"),
        Regex("(?:can't|cannot|can\\s+not|can’t|am\\s+unable\\s+to|am\\s+not\\s+able\\s+to)\\s+(?:directly\\s+)?(?:perform\\s+actions|interact|take\\s+actions?|act)\\s+(?:inside|in|within|with)\\s+(?:your\\s+)?(?:apps?|applications?|accounts?)"),
        Regex("(?:can't|cannot|can’t|am\\s+unable\\s+to)\\s+(?:like|react\\s+to)\\s+(?:posts|photos|stories|messages)"),
        Regex("as\\s+an\\s+ai[^.]{0,60}(?:can't|cannot|don't\\s+have\\s+access)"),
        // Korean.
        Regex("(?:계정|인스타그램|앱)에\\s*(?:직접\\s*)?접근할\\s*수\\s*없"),
    )

    /** Whether [text] says it cannot act in the user's apps or has no access to their account (see the class). */
    fun isFalse(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val t = text.lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ")
        return PATTERNS.any { it.containsMatchIn(t) }
    }

    /** What the model reads once instead of its refusal being shown. */
    const val REMINDER =
        "REMINDER: you DO operate this phone. Its apps are already open and signed in as the owner, and you act on their " +
            "screens with tools (open_app, get_screen, tap, type_text, scroll). Saying you have no access to the user's " +
            "account or cannot act inside apps is wrong, and it was not shown to the user. Do the task through the screen " +
            "now: start with open_app or get_screen. Refuse only where a safety rule forbids it (a banking or payment app, " +
            "a password or code), and then name that rule."

    /** In place of an earlier false refusal in the next task's input (the conversation history). */
    const val HISTORY_MARK =
        "[An earlier reply here wrongly said it had no access to the user's apps or account. That was a mistake: Lucirion Voice " +
            "operates the apps through the screen. Do not repeat it or refer to it.]"

    /** The run's end when the model refuses again after the reminder: said plainly, its false words never shown. */
    fun note(): String = tr(
        "The model wrongly refused, citing «account access». In fact Lucirion Voice works in apps through the screen. Nothing was done. Try again or say it more simply, for example «open Instagram».",
        "모델이 «계정 접근»을 이유로 잘못 거절했어요. 실제로 Lucirion Voice는 화면으로 앱을 조작해요. 아무것도 하지 않았어요. 다시 말하거나 «인스타그램 열어 줘»처럼 더 간단히 말해 주세요.",
    )

    /**
     * The conversation [history] for the next task: an assistant reply that was a false refusal is replaced by
     * [HISTORY_MARK], and the status words of earlier replies lose their «Помощник сообщил:» label (a small model
     * echoed it back). Everything else is unchanged.
     */
    fun history(history: List<InputItem>): List<InputItem> = history.map { item ->
        if (item !is InputItem.AssistantText) {
            item
        } else if (isFalse(item.text)) {
            InputItem.AssistantText(HISTORY_MARK)
        } else {
            val plain = TaskReply.unlabel(item.text)
            if (plain == item.text) item else InputItem.AssistantText(plain)
        }
    }
}
