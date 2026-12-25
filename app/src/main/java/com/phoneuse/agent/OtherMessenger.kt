package com.phoneuse.agent

import com.phoneuse.i18n.tr

/**
 * GOLOS K102: a messenger the user named that this app cannot do the request in: «напиши маме в вайбере привет» (Viber and
 * the others have no path of their own), «позвони маме в ватсапе» (no calls inside messengers). Such a request must never
 * go elsewhere: not the message to WhatsApp with «в вайбере» in its text, not an ordinary call. Without a model the honest
 * reason is said; with one the request is the model's, and no quick way touches it. Pure.
 */
internal object OtherMessenger {
    enum class Kind { MESSAGE, CALL }

    /** [app]: the messenger's name for the user, empty for a video call; [rest]: a call's words without it («позвони маме»). */
    data class Ask(val kind: Kind, val app: String, val rest: String) {
        fun refusal(): String = when (kind) {
            Kind.MESSAGE -> tr(
                "I cannot write in $app yet. Nothing was sent. I can write in WhatsApp or Telegram: say «write to mom on WhatsApp» and the text.",
                "$app 메시지는 아직 보낼 수 없어요. 아무것도 보내지 않았어요. WhatsApp이나 텔레그램으로는 보낼 수 있어요: «엄마에게 왓츠앱으로 써 줘»라고 하고 내용을 말해 주세요.",
            )
            Kind.CALL -> if (app.isEmpty()) tr(
                "I cannot make video calls yet. I did not call anywhere. For an ordinary call say: «$rest».",
                "영상 통화는 아직 걸 수 없어요. 아무 데도 전화하지 않았어요. 일반 전화를 걸려면 «$rest»라고 말해 주세요.",
            ) else tr(
                "I cannot call through $app yet. I did not call anywhere. For an ordinary call say: «$rest».",
                "$app 통화는 아직 걸 수 없어요. 아무 데도 전화하지 않았어요. 일반 전화를 걸려면 «$rest»라고 말해 주세요.",
            )
        }
    }

    private const val B = "(?<![\\p{L}\\p{N}])"
    private const val E = "(?![\\p{L}\\p{N}])"
    private const val WA = "ватсап\\p{L}*|вацап\\p{L}*|вотсап\\p{L}*|whatsapp"
    private const val TG = "телеграм\\p{L}*|телег[аеиу]|telegram|тг"

    /** The messengers with no path of their own, by the words people say after «в». */
    private val OTHERS = listOf(
        "Viber" to "вайбер(?:е|у|а|ом)?|вибер(?:е|у|а)?|viber",
        "Signal" to "сигнал(?:е|у)?|signal",
        "Instagram" to "инстаграм\\p{L}*|инст[аеу]|instagram|директ(?:е|у)?",
        "Facebook Messenger" to "мессенджер(?:е|у)?|messenger|фейсбук(?:е|у)?|facebook",
        "VK" to "вк|vk|вконтакте|контакт(?:е|ик|ике)",
        "Одноклассники" to "одноклассник(?:и|ах)",
        "MAX" to "макс(?:е)?|max",
        "Skype" to "скайп(?:е|у)?|skype",
        "Zoom" to "зум(?:е|у)?|zoom",
        "Discord" to "дискорд(?:е|у)?|discord",
        "WeChat" to "вичат(?:е)?|wechat",
        "imo" to "имо|imo",
    )

    private val NAMES = OTHERS.joinToString("|") { it.second }
    private val MAIL = Regex("^(?:на\\s+(?:электронную\\s+)?почту|по\\s+(?:электронной\\s+)?почте|на\\s+(?:емейл|имейл|e-?mail)|по\\s+(?:емейлу|имейлу|e-?mail))$E")
    private val IN = "(?:в|во|на|по|через|in|on|via)\\s+"
    /** K104: «на почту сходи», «на почту пришло письмо»: the post office or the box, not the way to write. */
    private val TO_THE_POST = Regex("^на\\s+почту\\s+(?:\\p{L}{2,}(?:и|й|ь|те)|\\p{L}+л(?:о|а|и)?|надо|нужно|не|нет|бы|уже|опять|снова|завтра|сегодня)$E")
    private val HERE = Regex("^(?:$IN)(?:$NAMES)$E")

    /** «напиши вайбер маме …»: the recogniser lost the «в»: only a name that is nothing else. */
    private val BARE = Regex("^(?:вайбер\\p{L}{0,2}|viber|инстаграм\\p{L}{0,2}|instagram)$E")
    private val OURS = Regex("^(?:$IN)?(?:$WA|$TG|смс|sms)$E")
    private val TAIL = Regex("\\s(?:$IN)((?:$NAMES))$")

    private val WRITE = Regex("^(?:напиши|напишите|написать|отправь|отправьте|отправить|скинь|скиньте|пошли|пошлите|передай|передайте|сообщи|сообщите|черкни|кинь|киньте|write|text|send)$E\\s*")
    private val THING = Regex("^(?:сообщение|сообщеньку|весточку|текст|a\\s+message|message)$E\\s*")
    private val OPEN = Regex("^(?:открой|откройте|запусти|зайди|перейди)\\s+(?:$IN)?((?:$NAMES|$WA|$TG))$E\\s*,?\\s+(?:(?:и|а|потом|там)\\s+)*")
    private val CALL = Regex("^(?:позвони(?:те|ть)?|звони|звякни(?:те)?|набери(?:те)?(?!\\s+(?:сообщение|текст))|набрать|перезвони(?:те)?|вызови(?:те)?|соедини(?:те)?|созвонись|свяжись|сделай\\s+(?:видео)?звонок|соверши\\s+(?:видео)?звонок|(?:аудио|видео)звонок|call|dial|ring|video\\s+call)$E")
    private val CALL_APP = Regex("$B(?:$IN)?(?:$WA|вайбер\\p{L}{0,2}|viber|инстаграм\\p{L}{0,2}|телеграм\\p{L}*|telegram|скайп(?:е|у)?|skype)$E(?:\\s+бизнес$E)?|$B(?:$IN)(?:$TG|$NAMES)$E")
    private val VIDEO = Regex("$B(?:(?:по|через|on|by)\\s+)?(?:видео(?:связи|связь|звонок|звонком|вызов|вызовом)?|video(?:\\s+call)?)$E")

    private val SECOND = Regex("\\s(?:открой|откройте|запусти|зайди|напиши|отправь|включи|поставь|найди|open)$E")

    /** What makes a messenger's name at the end a part of the text: «меня нет в вайбере», «я писала тебе в вайбере». */
    private val ABOUT = Regex("$B(?:не|нет|ни|пи[шс]\\p{L}*|напи[шс]\\p{L}*|ответ\\p{L}*|посмотр\\p{L}*|проверь\\p{L}*|зайд\\p{L}*|зайт\\p{L}*|скину\\p{L}*|отправил\\p{L}*|прислал\\p{L}*|(?:по|со)?звони\\p{L}*|(?:по|со)?звоним\\p{L}*|сижу|есть|жду|будет|будем|лежит|теперь)$E")
    /** Whether [text] (lower case) speaks of being, writing or looking in a messenger: its name after that is the text's own. */
    fun toldAbout(text: String): Boolean = ABOUT.containsMatchIn(text) || text.split(Regex("[^\\p{L}-]+")).any(com.phoneuse.agent.intent.Spoken::past)

    /** «в вайбере нет никого»: only of the place («в вайбере»); «в вайбер не звони мне» says where to write (K103). */
    private val NOT_THE_PLACE = Regex("^\\s+(?:не|нет|ничего|никого|никто|нельзя)$E")

    /** What [said] asks for in a messenger that this app cannot do it in, or null: every other request. */
    fun parse(said: String): Ask? {
        val low = com.phoneuse.agent.intent.Spoken.lead(said).trim().trimEnd('.', '!', '?', ' ').lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ")
        OPEN.find(low)?.let { m ->
            val next = low.substring(m.range.last + 1)
            // «открой вайбер и напиши маме привет»: what follows is to be done there, not wherever it is usual.
            if (WRITE.containsMatchIn(next)) return if (OURS.containsMatchIn(m.groupValues[1])) null else Ask(Kind.MESSAGE, label(m.groupValues[1]), next)
            if (CALL.containsMatchIn(next)) return Ask(Kind.CALL, label(m.groupValues[1]), next)
        }
        if (CALL.containsMatchIn(low)) return call(low)
        return message(low)
    }

    private fun call(low: String): Ask? {
        // «позвони маме и открой телеграм»: two requests, the call is an ordinary one.
        if (SECOND.containsMatchIn(low)) return null
        val app = CALL_APP.find(low)
        val video = VIDEO.find(low)
        if (app == null && video == null) return null
        var rest = low
        for (r in listOf(CALL_APP, VIDEO)) rest = rest.replace(r, " ")
        rest = rest.replace(Regex("\\s+"), " ").trim(' ', ',')
        val whom = rest.replace(Regex("^(?:сделай|соверши)?\\s*(?:аудио|видео)?(?:звонок)?\\s*"), "")
        if (!CALL.containsMatchIn(rest) || rest != whom) rest = if (whom.any { it in 'а'..'я' }) "позвони $whom" else ""
        if (' ' !in rest) rest = tr("call mom", "엄마에게 전화해")
        val word = app?.value?.trim()?.replace(Regex("^$IN"), "")
        return Ask(Kind.CALL, if (word == null) "" else label(word), rest)
    }

    private fun message(low: String): Ask? {
        val verb = WRITE.find(low) ?: return null
        var rest = low.substring(verb.range.last + 1)
        fun things() { while (true) rest = rest.substring((THING.find(rest) ?: return).range.last + 1) }
        things()
        // Right after the verb: «напиши в вайбере маме …».
        here(rest, bare = true)?.let { return it }
        if (OURS.containsMatchIn(rest)) return null
        // Right after the person: «напиши маме в вайбере …», «напиши Ивану Петрову сообщение в вайбер …».
        val near = Regex("[\\p{L}-]+|[,:.;]").findAll(rest).toList()
        if (near.isEmpty() || !near[0].value[0].isLetter() || near[0].value == "что") return null
        val length = QuickParser.person(near.map { it.value }).let { if (it.guess) 2 else it.words.coerceAtLeast(1) }
        for (n in setOf(length, 1)) {
            val last = near.getOrNull(n - 1) ?: continue
            val keep = rest
            rest = rest.substring(last.range.last + 1).trimStart()
            things()
            here(rest, bare = false)?.let { return it }
            if (OURS.containsMatchIn(rest)) return null
            rest = keep
        }
        // K104: «напиши маме, что нашла рецепт в инстаграме»: after «что» all of it is the text.
        if (Regex("^[\\p{L}-]+(?:\\s+[\\p{L}-]+)?\\s*,?\\s*(?:что|чтобы)$E").containsMatchIn(rest)) return null
        // Said last: «напиши маме привет в вайбере»; a text set off by a colon is all text.
        if (':' in rest) return null
        val tail = TAIL.find(rest) ?: return null
        val text = rest.substring(near[0].range.last + 1, tail.range.first)
        return if (toldAbout(text)) null else Ask(Kind.MESSAGE, label(tail.groupValues[1]), rest)
    }

    private fun here(rest: String, bare: Boolean): Ask? {
        MAIL.find(rest)?.let { m -> if (TO_THE_POST.containsMatchIn(rest)) return null else m }
        if (MAIL.containsMatchIn(rest)) return Ask(Kind.MESSAGE, tr("mail", "메일"), rest)
        val m = HERE.find(rest) ?: (if (bare) BARE.find(rest) else null) ?: return null
        if (m.value.trimEnd().last() in "еах" && NOT_THE_PLACE.containsMatchIn(rest.substring(m.range.last + 1))) return null
        if (Regex("^\\s+(?:зайди|зайдите|заходи|загляни|зайти|вступи)$E").containsMatchIn(rest.substring(m.range.last + 1))) return null
        return Ask(Kind.MESSAGE, label(m.value.replace(Regex("^$IN"), "")), rest)
    }

    private fun label(word: String): String = when {
        Regex("^(?:$WA)").containsMatchIn(word) -> "WhatsApp"
        Regex("^(?:$TG)$").containsMatchIn(word) -> "Telegram"
        else -> OTHERS.firstOrNull { Regex("^(?:${it.second})").matches(word) }?.first ?: word
    }

    // ---- a reply to a notification ---------------------------------------------------------------------------------

    private val REPLY_APP = Regex("^(?:$IN)((?:$WA|$TG|$NAMES))$E\\s*(?:бизнес$E\\s*)?(?:[,:]\\s*)?(?:что$E\\s*)?")

    /**
     * «ответь маме в вайбере ок»: the reply's [text] starts with where to answer: that messenger's name and the text
     * itself, or null. A reply must not go to the same person's message of another messenger.
     */
    fun replyIn(text: String): Pair<String, String>? {
        val low = text.lowercase().replace('ё', 'е')
        val m = REPLY_APP.find(low)?.takeIf { low.length == text.length } ?: return null
        if (NOT_THE_PLACE.containsMatchIn(low.substring(m.groups[1]!!.range.last + 1))) return null
        val rest = text.substring(m.range.last + 1).trim()
        return if (rest.isEmpty()) null else label(m.groupValues[1]) to rest.replaceFirstChar { it.uppercase() }
    }
}
